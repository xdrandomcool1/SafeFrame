/* The aura: the light around whatever the page is about at that moment.

   One fixed canvas behind the page. Every dark section is a "station": it names one or two boxes
   (a phone, the film, the wordmark) and a palette. Between two stations the light goes out on one
   box and comes up on the next with the scroll position, forwards and backwards.

   Nothing loops: the light drifts only while the page scrolls, the pointer moves or a pulse runs,
   then it comes to rest and no more frames are drawn. Without WebGL the canvas stays hidden and
   the CSS light in site.css (.aura) is what the visitor sees. No library. */
/* global window, document, requestAnimationFrame */
(function () {
  'use strict';

  var VERT = 'attribute vec2 a;void main(){gl_Position=vec4(a,0.,1.);}';
  var FRAG = [
    'precision highp float;',
    'uniform vec2 R;uniform float K,T,rA,rB,S,I,M,PT;',
    'uniform vec4 A,B,P;uniform vec3 C0,C1,C2,BG;',
    'float h(vec2 p){p=fract(p*vec2(.1031,.1130));p+=dot(p,p.yx+33.33);return fract((p.x+p.y)*p.x);}',
    'float n(vec2 p){vec2 i=floor(p),f=fract(p);f=f*f*(3.-2.*f);',
    ' return mix(mix(h(i),h(i+vec2(1,0)),f.x),mix(h(i+vec2(0,1)),h(i+vec2(1,1)),f.x),f.y);}',
    'float fb(vec2 p){return n(p)*.6+n(p*2.1+7.)*.28+n(p*4.3+3.)*.12;}',
    // signed distance to a rounded box: b = centre, half size
    'float sd(vec2 p,vec4 b,float r){vec2 q=abs(p-b.xy)-b.zw+r;return length(max(q,0.))+min(max(q.x,q.y),0.)-r;}',
    'float smin(float a,float b,float k){float x=max(k-abs(a-b),0.)/k;return min(a,b)-x*x*k*.25;}',
    'void main(){',
    ' vec2 p=vec2(gl_FragCoord.x,R.y*K-gl_FragCoord.y)/K;',
    ' vec2 q=p/(S*1.5+120.);',
    ' vec2 w=vec2(fb(q+vec2(T*.31,-T*.23)),fb(q+vec2(5.2-T*.27,1.3+T*.19)))-.5;',
    ' float raw=sd(p,A,rA);',
    ' float d=sd(p+w*S*.9,A,rA);',
    ' if(M>.001){float far=(1.-M)*1400.;raw=min(raw,sd(p,B,rB)+far);d=smin(d,sd(p-w*S*.9,B,rB)+far,S*1.1);}',
    ' float e=max(min(d,raw+S*.35),0.);',
    ' float rim=exp(-max(raw,0.)/(S*.055+3.));',
    ' float fold=fb(q*1.7+w*2.2+vec2(-T*.4,T*.33));',
    ' float veil=smoothstep(.22,.78,fold);',
    ' float g1=exp(-e/(S*.26));',
    ' float g2=exp(-e/(S*.62));',
    ' float g3=exp(-e/(S*1.5));',
    ' vec3 g=C0*(rim*.95+g1*g1*(.25+.6*veil))+C1*(g1*.55+g2*(.18+.8*veil))+C2*g3*(.5+.75*(1.-veil));',
    // a pulse: one ring of light leaving a box
    ' if(P.w>0.){float x=(length(p-P.xy)-P.z)/(60.+P.z*.16);g+=mix(C0,C1,.5)*exp(-x*x)*P.w;}',
    // inside the box itself it is nearly dark: a ring of light, like the edge of an eclipse
    ' g*=I*mix(.05,1.,smoothstep(-S*.22-8.,0.,raw));',
    ' vec3 c=BG+(1.-BG)*(1.-exp(-g));',
    // film grain, which also keeps the slow gradients free of bands
    ' c+=(h(gl_FragCoord.xy+PT)-.5)*.028;',
    ' gl_FragColor=vec4(c,1.);}'
  ].join('\n');

  // Light colours, from the brand: sand and terracotta as they glow, sage and forest as they fade.
  var hex = function (s) { return [1, 3, 5].map(function (i) { return parseInt(s.substr(i, 2), 16) / 255; }); };
  var LIGHT = {
    ember: ['#ffc98c', '#ff6430', '#1c5f4c', '#0a0e0c'],
    sage: ['#eef3cf', '#7fb07a', '#175a55', '#0a0f0d'],
    blaze: ['#ffc084', '#ff431c', '#7a1f14', '#110906'],
    ash: ['#c9cdbb', '#55695a', '#1b2b26', '#090c0a'],
    dawn: ['#ffd9a4', '#ff7d3c', '#8f3322', '#0c0e0b'],
    dusk: ['#f5c08a', '#c4502c', '#1b5044', '#0a0e0c']
  };
  Object.keys(LIGHT).forEach(function (k) { LIGHT[k] = LIGHT[k].map(hex); });

  function make(canvas, moving) {
    var gl = canvas.getContext('webgl', { alpha: false, antialias: false, depth: false, stencil: false, powerPreference: 'low-power' });
    if (!gl) return null;
    var u = {}, W = 0, H = 0, K = 0.5, flow = 3.2, energy = 0, raf = false, last = 0, pulse = null, now = null, lost = false;

    function shader(type, src) {
      var s = gl.createShader(type);
      gl.shaderSource(s, src); gl.compileShader(s);
      return gl.getShaderParameter(s, gl.COMPILE_STATUS) ? s : null;
    }
    function setup() {
      var v = shader(gl.VERTEX_SHADER, VERT), f = shader(gl.FRAGMENT_SHADER, FRAG), prog = gl.createProgram();
      if (!v || !f) return false;
      gl.attachShader(prog, v); gl.attachShader(prog, f); gl.linkProgram(prog);
      if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) return false;
      gl.useProgram(prog);
      gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
      var a = gl.getAttribLocation(prog, 'a');
      gl.enableVertexAttribArray(a); gl.vertexAttribPointer(a, 2, gl.FLOAT, false, 0, 0);
      'R K T A B P rA rB S I M PT C0 C1 C2 BG'.split(' ').forEach(function (x) { u[x] = gl.getUniformLocation(prog, x); });
      return true;
    }
    function size() {
      W = canvas.clientWidth; H = canvas.clientHeight;
      // The light is soft: half resolution is plenty, and a phone draws even less.
      K = W < 700 ? 0.6 : W > 1800 ? 0.4 : 0.5;
      canvas.width = Math.max(1, Math.round(W * K)); canvas.height = Math.max(1, Math.round(H * K));
      gl.viewport(0, 0, canvas.width, canvas.height);
      wake();
    }
    function draw(t) {
      raf = false;
      if (!now || lost || document.hidden) { last = 0; return; }
      var dt = last ? Math.min(50, t - last) : 16;
      last = t;
      energy *= Math.exp(-dt / 620);
      flow += dt * 0.001 * energy;
      var pw = 0, pr = 0;
      if (pulse) {
        pulse.t += dt / pulse.ms;
        if (pulse.t >= 1) pulse = null;
        else { pr = (1 - Math.pow(1 - pulse.t, 2.4)) * pulse.reach; pw = Math.pow(1 - pulse.t, 1.7) * pulse.power; }
      }
      gl.uniform2f(u.R, W, H); gl.uniform1f(u.K, K); gl.uniform1f(u.T, flow);
      gl.uniform4f(u.A, now.a[0], now.a[1], now.a[2], now.a[3]); gl.uniform1f(u.rA, now.a[4]);
      gl.uniform4f(u.B, now.b[0], now.b[1], now.b[2], now.b[3]); gl.uniform1f(u.rB, now.b[4]);
      gl.uniform1f(u.M, now.m); gl.uniform1f(u.S, now.s); gl.uniform1f(u.I, now.i); gl.uniform1f(u.PT, 1);
      gl.uniform4f(u.P, pulse ? pulse.x : 0, pulse ? pulse.y : 0, pr, pw);
      gl.uniform3fv(u.C0, now.c[0]); gl.uniform3fv(u.C1, now.c[1]); gl.uniform3fv(u.C2, now.c[2]); gl.uniform3fv(u.BG, now.c[3]);
      gl.drawArrays(gl.TRIANGLES, 0, 3);
      if (energy > 0.012 || pulse) wake(); else last = 0;
    }
    function wake() { if (!raf) { raf = true; requestAnimationFrame(draw); } }

    if (!setup()) return null;
    canvas.addEventListener('webglcontextlost', function (e) { e.preventDefault(); lost = true; canvas.classList.remove('on'); });
    canvas.addEventListener('webglcontextrestored', function () { lost = !setup(); if (!lost) { canvas.classList.add('on'); size(); } });
    document.addEventListener('visibilitychange', function () { if (!document.hidden) wake(); });
    size();
    canvas.classList.add('on');
    return {
      size: size,
      /** The light for this scroll position. */
      show: function (state) { now = state; wake(); },
      /** Lets the light drift for a moment; v is about 0..1. */
      stir: function (v) { if (moving) { energy = Math.min(1.5, energy + v); wake(); } },
      /** One ring of light from a point (viewport pixels). */
      pulse: function (x, y, power, reach, ms) {
        if (!moving) return;
        pulse = { x: x, y: y, t: 0, power: power || 0.8, reach: reach || 900, ms: ms || 1300 };
        energy = Math.min(1.5, energy + 0.6);
        wake();
      }
    };
  }

  // Everything between two states is a straight mix, so scrolling back plays it backwards.
  var num = function (a, b, t) { return a + (b - a) * t; };
  var list = function (a, b, t) { return a.map(function (v, i) { return num(v, b[i], t); }); };
  window.SFAura = {
    make: make,
    light: LIGHT,
    mixLight: function (a, b, t) { return t <= 0 ? a : t >= 1 ? b : a.map(function (c, i) { return list(c, b[i], t); }); },
    mix: function (a, b, t) {
      if (t <= 0) return a;
      if (t >= 1) return b;
      // It goes out on one box and lights up on the next: halfway there is no light at all, so it
      // never frames an empty spot between the two.
      var at = t < 0.5 ? a : b, left = Math.pow(Math.abs(2 * t - 1), 0.8);
      return {
        a: at.a, b: at.b, m: at.m, s: num(a.s, b.s, t), i: at.i * left,
        c: window.SFAura.mixLight(a.c, b.c, t)
      };
    }
  };
})();
