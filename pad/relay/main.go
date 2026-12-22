// Single pair, memory-only relay. The payload is sealed by the endpoints.
package main

import (
	"crypto/sha256"
	"crypto/subtle"
	"crypto/tls"
	"encoding/hex"
	"log"
	"net/http"
	"os"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

type peer struct {
	*websocket.Conn
	writeMu sync.Mutex
}

func (p *peer) send(kind int, data []byte) error {
	p.writeMu.Lock()
	defer p.writeMu.Unlock()
	p.SetWriteDeadline(time.Now().Add(35 * time.Second))
	return p.WriteMessage(kind, data)
}

type relay struct {
	mu     sync.Mutex
	slots  [2]*peer
	hashes [2]string
}

func (r *relay) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	auth := req.Header.Get("Authorization")
	hash := sha256.Sum256([]byte(strings.TrimPrefix(auth, "Bearer ")))
	role := -1
	for i, key := range r.hashes {
		if subtle.ConstantTimeCompare([]byte(hex.EncodeToString(hash[:])), []byte(key)) == 1 {
			role = i
		}
	}
	if role < 0 || req.URL.Path != "/pad" || !strings.HasPrefix(auth, "Bearer ") || req.Header.Get("Origin") != "" {
		http.NotFound(w, req)
		return
	}
	up := websocket.Upgrader{HandshakeTimeout: 5 * time.Second}
	conn, err := up.Upgrade(w, req, nil)
	if err != nil {
		return
	}
	p := &peer{Conn: conn}
	defer p.Close()
	conn.SetReadLimit(6 << 20)
	conn.SetReadDeadline(time.Now().Add(50 * time.Second))
	conn.SetPongHandler(func(string) error { return conn.SetReadDeadline(time.Now().Add(50 * time.Second)) })
	done := make(chan struct{})
	defer close(done)
	go func() {
		ticker := time.NewTicker(15 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-done:
				return
			case <-ticker.C:
				if p.WriteControl(websocket.PingMessage, nil, time.Now().Add(6*time.Second)) != nil {
					p.Close()
					return
				}
			}
		}
	}()
	r.mu.Lock()
	if old := r.slots[role]; old != nil {
		old.Close()
	}
	r.slots[role] = p
	other := r.slots[1-role]
	if other != nil {
		// Notify the requester first, then the tablet starts a fresh session.
		for _, c := range r.slots {
			if c.send(websocket.TextMessage, []byte("ready")) != nil {
				c.Close()
			}
		}
	} else {
		p.send(websocket.TextMessage, []byte("waiting"))
	}
	r.mu.Unlock()
	defer func() {
		r.mu.Lock()
		defer r.mu.Unlock()
		if r.slots[role] == p {
			r.slots[role] = nil
			if q := r.slots[1-role]; q != nil {
				q.send(websocket.TextMessage, []byte("waiting"))
			}
		}
	}()
	for {
		kind, data, err := conn.ReadMessage()
		if err != nil || kind != websocket.BinaryMessage {
			return
		}
		r.mu.Lock()
		current, q := r.slots[role], r.slots[1-role]
		r.mu.Unlock()
		if current != p {
			return
		}
		if q != nil && q.send(kind, data) != nil {
			q.Close()
		}
	}
}

func main() {
	r := &relay{hashes: [2]string{os.Getenv("DESKTOP_HASH"), os.Getenv("PAD_HASH")}}
	if r.hashes[0] == r.hashes[1] {
		log.Fatal("invalid pair")
	}
	for _, h := range r.hashes {
		if _, err := hex.DecodeString(h); len(h) != 64 || err != nil {
			log.Fatal("invalid credential")
		}
	}
	s := http.Server{Addr: "0.0.0.0:443", Handler: r, ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 10 * time.Second,
		MaxHeaderBytes: 8192, TLSNextProto: map[string]func(*http.Server, *tls.Conn, http.Handler){},
		TLSConfig: &tls.Config{MinVersion: tls.VersionTLS12}}
	log.Fatal(s.ListenAndServeTLS("server.crt", os.Getenv("CREDENTIALS_DIRECTORY")+"/server.key"))
}
