// Prints a real TLS ClientHello as hex. argv: server name, "small" (~360 B) or "big" (~1550 B, post-quantum key, two segments).
const net = require('net'), tls = require('tls');
const [, , name, size] = process.argv;
const sink = net.createServer((c) => {
  let b = Buffer.alloc(0);
  c.on('error', () => {});
  c.on('data', (d) => {
    b = Buffer.concat([b, d]);
    if (b.length >= 5 && b.length >= 5 + b.readUInt16BE(3)) { console.log(b.toString('hex')); process.exit(0); }
  });
}).listen(0, '127.0.0.1', () => tls.connect({
  port: sink.address().port, host: '127.0.0.1', servername: name, rejectUnauthorized: false,
  ALPNProtocols: ['h2', 'http/1.1'], ecdhCurve: size === 'big' ? 'X25519MLKEM768:X25519' : 'X25519',
}).on('error', () => process.exit(1)));
