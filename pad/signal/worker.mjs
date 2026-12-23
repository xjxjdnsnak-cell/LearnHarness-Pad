// No durable storage. A room exists only for two concurrent signaling sockets.
export default {
  async fetch(request, env) {
    const url=new URL(request.url);
    if(url.pathname==="/health" && request.method==="GET")
      return Response.json({protocol:"lhpad-2"});
    const auth=/^Bearer ([dp])-([a-f0-9]{64})$/.exec(request.headers.get("Authorization")||"");
    if(!auth || url.pathname!=="/signal" || url.search || request.method!=="GET" ||
        request.headers.has("Origin") || request.headers.get("Upgrade")?.toLowerCase()!=="websocket")
      return new Response(null,{status:404});
    const room=env.ROOMS.get(env.ROOMS.idFromName(auth[2]));
    return room.fetch("https://room/"+auth[1],{headers:{Upgrade:"websocket"}});
  }
};

export class Room {
  constructor(ctx){this.ctx=ctx;}
  find(side){return this.ctx.getWebSockets(side).find(ws=>ws.readyState===1);}
  async fetch(request){
    const side=new URL(request.url).pathname.slice(1);
    if(this.find(side))return new Response(null,{status:409});
    const [client,socket]=Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(socket,[side]);
    socket.serializeAttachment({side,frames:0,bytes:0});
    const d=this.find("d"),p=this.find("p");
    if(d && p){d.send("ready");p.send("ready");}
    else socket.send("waiting");
    return new Response(null,{status:101,webSocket:client});
  }
  webSocketMessage(socket,data){
    const state=socket.deserializeAttachment();
    if(!(data instanceof ArrayBuffer) || data.byteLength<29 || data.byteLength>65536 ||
       ++state.frames>160 || (state.bytes+=data.byteLength)>262144)
      return socket.close(1008,"Signal limit");
    socket.serializeAttachment(state);
    this.find(state.side==="d"?"p":"d")?.send(data);
  }
  webSocketClose(socket){
    const {side}=socket.deserializeAttachment();
    if(!this.find(side))this.find(side==="d"?"p":"d")?.send("waiting");
    socket.close(1000);
  }
  webSocketError(socket){this.webSocketClose(socket);}
}
