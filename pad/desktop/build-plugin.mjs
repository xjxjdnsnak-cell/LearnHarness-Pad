// Bundle the Node backend for the desktop host, which has no project node_modules.
import { build } from "esbuild";
import { copyFile, mkdir } from "node:fs/promises";
import { join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { createRequire } from "node:module";

const source = fileURLToPath(new URL("./usb-handwriting/", import.meta.url));
const output = resolve(process.argv[2] || "dist/pad/usb-handwriting");
if (output === resolve(source)) throw new Error("Use a separate output directory");
await mkdir(output, {recursive:true});
await build({
  entryPoints:[join(source,"backend.cjs")], outfile:join(output,"backend.cjs"),
  platform:"node", format:"cjs", bundle:true,
  define:{"process.env.WS_NO_BUFFER_UTIL":"true","process.env.WS_NO_UTF_8_VALIDATE":"true"},
  external:["bufferutil","utf-8-validate"],
  plugins:[{name:"pad-rtc",setup(build){
    build.onResolve({filter:/^@node-datachannel\/win32-x64-msvc$/},()=>({path:"./node_datachannel.node",external:true}));
  }}]
});
await build({entryPoints:[join(source,"main.js")],outfile:join(output,"main.js"),
  platform:"browser",format:"esm",bundle:true});
for (const name of ["manifest.json","styles.css"]) {
  await copyFile(join(source,name),join(output,name));
}
await copyFile(new URL("../../node_modules/ws/LICENSE",import.meta.url),join(output,"LICENSE-ws.txt"));
const require=createRequire(import.meta.url);
await copyFile(require.resolve("@node-datachannel/win32-x64-msvc"),join(output,"node_datachannel.node"));
await copyFile(new URL("./node_modules/node-datachannel/LICENSE",import.meta.url),join(output,"LICENSE-node-datachannel.txt"));
