import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { mkdtemp,rm,mkdir,writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { projectList, Notes } from "./usb-handwriting/notes.cjs";

const org={version:1,folders:[
  {id:"m",name:"数学",parentId:null,importPath:"private"},
  {id:"f",name:"函数",parentId:"m"},
  {id:"q",name:"二次函数",parentId:"f"},
  {id:"s",name:"物理",parentId:null}
],placements:{session:{folderId:"q",name:"private"}}};

test("nested sessions send only top-level project IDs and names",()=>{
  const {projects,project}=projectList(org,"session");
  assert.deepEqual(projects,[{id:"m",name:"数学"},{id:"s",name:"物理"}]);
  assert.equal(project,"m");
  assert.equal(projectList(org,"other").project,"");
  assert.throws(()=>projectList({...org,folders:[{id:"q",parentId:"q",name:"x"}]},"session"));
});

test("only changed note bodies sync; offline copies support rename, trash and restore",async t=>{
  const root=await mkdtemp(join(tmpdir(),"pad-notes-"));
  t.after(()=>rm(root,{recursive:true,force:true}));
  await mkdir(join(root,"graph"));
  const write=state=>writeFile(join(root,"graph/source-organization.json"),JSON.stringify(state));
  await write(org);
  const ctx={dataDirectory:join(root,"plugin"),learning:{directory:root}};
  let book=new Notes(ctx);
  const input={op:"notes",owner:randomUUID()};
  const note={uid:"note-"+randomUUID(),title:"函数",project:"m",tags:"图",feedback:"feedback",prompt:"question",
    modified:1,count:1,version:randomUUID(),favorite:true,trash:false,png:"iVBORw0KGgo="};
  const other={...note,uid:"note-"+randomUUID(),title:"第二份",version:randomUUID()};
  const picks=[];
  const send=async m=>{
    const notes=[note,other];
    assert.equal(m.op,"notes");
    if(m.pick) picks.push(m.pick);
    const picked=notes.find(n=>n.uid===m.pick);
    return {index:notes.map(({uid,version})=>({uid,version})),note:picked?.trash?
      {uid:picked.uid,trash:true,modified:2,version:picked.version}:picked};
  };
  const sync=()=>book.run(input,send);
  assert.equal((await sync()).pending,2);
  assert.equal((await sync()).pending,1);
  assert.equal((await sync()).pending,0);
  assert.deepEqual(picks,[note.uid,other.uid]);
  book=new Notes(ctx);
  const read=()=>book.run({op:"note",uid:note.uid});
  assert.deepEqual(await read(),note);
  await write({...org,folders:[{...org.folders[0],name:"数学课"}]});
  const cached=await book.run({op:"library"});
  assert.equal(cached.projects[0].name,"数学课");
  assert.equal(cached.notes.length,2);
  assert.ok(!("png" in cached.notes[0]));
  await sync();
  assert.equal(picks.length,2);
  note.trash=true;
  note.version=randomUUID();
  await sync();
  assert.equal((await sync()).notes.length,1);
  assert.ok(!("prompt" in await read()));
  note.trash=false;
  note.version=randomUUID();
  await sync();
  assert.equal((await sync()).notes.length,2);
  assert.equal((await read()).feedback,"feedback");
  await assert.rejects(book.run({op:"note",uid:"../settings"}));
  await assert.rejects(book.run(input,async()=>({index:[{uid:"../paper.db",version:randomUUID()}]})));
  await write({version:2});
  await assert.rejects(sync);
  assert.deepEqual(await read(),note);
});

test("desktop edits persist offline, survive lost acknowledgements and preserve tablet attachments",async t=>{
  const root=await mkdtemp(join(tmpdir(),"pad-edit-"));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const ctx={dataDirectory:root,learning:{directory:root}};
  let book=new Notes(ctx);
  const fields={title:"极限",body:"$x^2$",favorite:false,trash:false,project:"",tags:"a,b a"};
  const {saved:uid}=await book.run({op:"saveNote",fields});
  const read=()=>book.run({op:"note",uid});
  const local=await read();
  assert.equal(local.tags,"a b");
  assert.equal(local.outbox.base,null);
  const input={op:"notes",owner:randomUUID()};
  let sent;
  await assert.rejects(book.run(input,async m=>{sent=m.push;throw Error("offline");}));
  book=new Notes(ctx);
  const remote={...sent.fields,uid,count:12,modified:1,version:randomUUID(),prompt:"q",feedback:"f",png:"iVBORw0KGgo="};
  const packet={schema:2,index:[{uid,version:remote.version}],note:remote};
  await assert.rejects(book.run(input,async()=>({...packet,ack:randomUUID()})));
  assert.equal((await read()).version,local.version);
  const result=await book.run(input,async m=>{
    assert.deepEqual(m.push,sent);
    assert.equal(m.pick,uid);
    return {...packet,ack:m.push.token};
  });
  assert.equal(result.pending,0);
  assert.deepEqual(await read(),remote);
  async function save(patch) {
    const old=await read();
    return book.run({op:"saveNote",uid,version:old.version,fields:{...old,...patch}});
  }
  await save({title:"新标题",prompt:"overwrite",png:"invalid"});
  await save({body:"新正文",favorite:true,project:"math"});
  const removed=await save({trash:true});
  assert.equal(removed.notes.length,0);
  assert.equal(removed.trash[0].uid,uid);
  await save({trash:false});
  const pending=await read();
  assert.equal(pending.outbox.base.version,remote.version);
  assert.equal(pending.outbox.base.title,remote.title);
  assert.equal(pending.title,"新标题");
  assert.equal(pending.body,"新正文");
  assert.equal(pending.prompt,"q");
  assert.equal(pending.png,remote.png);
  await assert.rejects(save({body:"x".repeat(48001)}));
  await assert.rejects(book.run({op:"saveNote",uid,fields,version:randomUUID()}));
  assert.deepEqual(await read(),pending);
});

test("v14 tombstones are fetched once from an upgraded tablet even without a version change",async t=>{
  const root=await mkdtemp(join(tmpdir(),"pad-upgrade-"));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const uid="note-"+randomUUID(),version=randomUUID();
  await mkdir(join(root,"notebook"));
  const stub={uid,version,trash:true,modified:1};
  await writeFile(join(root,"notebook",uid+".json"),JSON.stringify(stub));
  const book=new Notes({dataDirectory:root,learning:{directory:root}});
  const note={...stub,title:"old",tags:"",body:"",project:"",favorite:false,png:"",prompt:"",feedback:"",count:0};
  const sync=()=>book.run({op:"notes",owner:randomUUID()},async m=>({
    schema:2,index:[{uid,version}],note:m.pick===uid?note:undefined
  }));
  assert.equal((await sync()).pending,1);
  assert.equal((await sync()).trash[0].title,"old");
  assert.equal((await sync()).pending,0);
});
