package main

import (
	"crypto/sha256"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

func TestRelay(t *testing.T) {
	hash := func(s string) string { return fmt.Sprintf("%x", sha256.Sum256([]byte(s))) }
	srv := httptest.NewServer(&relay{hashes: [2]string{hash("pc"), hash("pad")}})
	defer srv.Close()
	dial := func(token string) (*websocket.Conn, *http.Response, error) {
		return websocket.DefaultDialer.Dial("ws"+strings.TrimPrefix(srv.URL, "http")+"/pad",
			http.Header{"Authorization": {"Bearer " + token}})
	}
	_, res, err := dial("invalid")
	if err == nil || res == nil || res.StatusCode != 404 {
		t.Fatal("accepted unknown token")
	}
	res.Body.Close()
	connect := func(token string) *websocket.Conn {
		c, _, err := dial(token)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { c.Close() })
		return c
	}
	expect := func(c *websocket.Conn, kind int, want string) {
		c.SetReadDeadline(time.Now().Add(2 * time.Second))
		typ, msg, err := c.ReadMessage()
		if err != nil || typ != kind || string(msg) != want {
			t.Fatalf("expected %s, got %s (%v)", want, msg, err)
		}
	}
	pc := connect("pc")
	expect(pc, 1, "waiting")
	pad := connect("pad")
	expect(pc, 1, "ready")
	expect(pad, 1, "ready")
	if err := pc.WriteMessage(2, []byte("request")); err != nil {
		t.Fatal(err)
	}
	expect(pad, 2, "request")
	if err := pad.WriteMessage(2, []byte("reply")); err != nil {
		t.Fatal(err)
	}
	expect(pc, 2, "reply")
	pad.Close()
	expect(pc, 1, "waiting")
	pad = connect("pad")
	expect(pc, 1, "ready")
	expect(pad, 1, "ready")
}
