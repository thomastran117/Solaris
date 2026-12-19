/**
 * Preloaded into the production server (`node --require`), so the backend can tell visitors apart.
 *
 * Next.js passes a visitor's own `X-Forwarded-For` through the /api rewrite unchanged. This appends
 * the address that actually connected, as a reverse proxy does. The backend reads the list from the
 * right and stops at the first address it doesn't trust, so entries a visitor made up are ignored.
 */
const http = require("node:http");

const emit = http.Server.prototype.emit;

http.Server.prototype.emit = function (event, request, ...rest) {
  if (event === "request" || event === "upgrade") {
    const peer = request.socket.remoteAddress;
    const received = request.headers["x-forwarded-for"];
    if (peer) {
      request.headers["x-forwarded-for"] = received
        ? `${received}, ${peer}`
        : peer;
    }
  }
  return emit.call(this, event, request, ...rest);
};
