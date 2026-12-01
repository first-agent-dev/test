# Pinned HEV TUN-to-SOCKS sources

This source tree is vendored from `heiher/hev-socks5-tunnel` commit
`867e1e59dcf30ed75c0ee840991e441539fafb92`. Its recursive submodules are pinned
by the upstream gitlinks:

| Path | Repository | Commit |
|---|---|---|
| `src/core` | `heiher/hev-socks5-core` | `f8c08a64482c22c48a971bde22ce47c113b4d7af` |
| `third-part/hev-task-system` | `heiher/hev-task-system` | `ded55c412b3951bc7decb5cb3b9135701e762998` |
| `third-part/lwip` | `heiher/lwip` | `8115cd6150ab32500db3d4d8bd8ad7ec6648534c` |
| `third-part/yaml` | `heiher/yaml` | `0c82efd10dc67b9e7f159d2c7f5d1dc3c1b5bc11` |

Upstream: <https://github.com/heiher/hev-socks5-tunnel/tree/867e1e59dcf30ed75c0ee840991e441539fafb92>
Licenses: upstream `LICENSE` (MIT); `src/core/LICENSE`, task-system and yaml
notices (MIT); lwIP's `LICENSE` (BSD-3-Clause). All notices remain in the
vendored source tree.

`CMakeLists.txt` mirrors the upstream Android.mk source/include/compile setup,
with upstream `src/hev-jni.c` deliberately excluded. That JNI wrapper binds to
`hev.htproxy.TProxyService` and its running flag only means that a worker thread
was created; it is not an app-owned API or a truthful tunnel-readiness signal.
The app-owned JNI shim in `../hev_jni.c` exposes the immutable revision marker,
upstream statistics API, and a blocking run/stop seam over the Android-owned TUN
file descriptor. Its initialization callback is sent only after configuration,
task-system, lwIP, and tunnel initialization succeed; service-level `READY`
additionally waits for that callback and lifecycle persistence. No upstream source
logic was edited for this build integration.

The pin documents source provenance; the API 37 CI build and instrumentation
smoke test are the verification gates for the app's compiled/packaged library.
They do not establish TUN traffic, DNS, UDP, IPv6, or VPN acceptance.
