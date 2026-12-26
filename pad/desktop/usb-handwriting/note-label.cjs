// Use the full field before clipping a search result, so a cut cannot split math delimiters.
const symbols={times:"×",cdot:"·",leq:"≤",geq:"≥",neq:"≠",pi:"π",theta:"θ",alpha:"α",beta:"β",infty:"∞"};
function label(text) {
  return text.replace(/\*\*([^*\n]+?)\*\*/g,"$1").replace(/\$\$?([^$\n]+?)\$\$?/g,(_,math)=>
    math.replace(/\\(times|cdot|leq|geq|neq|pi|theta|alpha|beta|infty)(?![A-Za-z])/g,(_,op)=>symbols[op])
      .replace(/\^2(?![0-9])/g,"²").replace(/\^3(?![0-9])/g,"³"));
}

module.exports={label};
