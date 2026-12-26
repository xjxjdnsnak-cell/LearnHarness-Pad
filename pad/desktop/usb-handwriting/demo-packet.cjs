// No arbitrary page metadata, mobile control commands, cookies or file paths.
function demoPacket(value) {
  if (!value || typeof value.id!=="string" || !/^[a-f0-9-]{36}$/.test(value.id) ||
      typeof value.title!=="string" || !value.title.trim() || value.title.length>120) return;
  const demo={id:value.id,title:value.title};
  if (value.large===true || (typeof value.html==="string" && JSON.stringify(value.html).length>320000))
    return {...demo,large:true};
  if (typeof value.html==="string" && value.html.trim()) demo.html=value.html;
  return demo;
}

// A full-size worksheet image can fill one transport frame. The tablet asks
// again until it has the document, so give the image and writing priority.
function deferDemoForFigure(packet) {
  if (packet.figure && packet.demo?.html) {
    const {id,title}=packet.demo;
    packet.demo={id,title};
  }
}
module.exports={demoPacket,deferDemoForFigure};
