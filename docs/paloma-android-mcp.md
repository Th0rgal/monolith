# Paloma Android MCP server

Exposes Paloma's `phone_*` tools (`phone_open_app`, `phone_open_url`, `phone_screen`, `phone_tap`,
`phone_type`, `phone_gesture`, `phone_take_photo`, `phone_context`, `phone_system`) as an MCP server
(Streamable HTTP, JSON responses) on port **8765**. `sidesystem_exec`, memory and Orb tools are NOT exposed.

* Loopback `127.0.0.1:8765` — always listening, inert without a lease.
* Mesh — binds to the `lean-mesh` WireGuard address (else any `wg*`) only while a `remote` lease is live.

## Getting a lease (time-bounded, 30 s – 60 min, in-memory only)
1. **Biometric**: `POST /lease/request {"ttl_sec":600,"remote":false,"label":"claude-code"}` (loopback) →
   Monolith shows a biometric/device-credential prompt → poll `GET /lease/request?id=<request_id>` once
   for `{"status":"approved","token":"plm_…"}`. Max one pending prompt; 3 denials → 5 min cooldown.
2. **SideSystem local secret**: `POST /lease` with header `X-Paloma-Local-Secret` (contents of
   `files/paloma-agent-local-secret`, owner-only) → `{"token":…}`.

While a lease is live, `files/paloma-agent-lease.token` (owner-only) holds the latest token for SideSystem.

Use `Authorization: Bearer plm_…` on `POST /mcp`. Requests with an `Origin` header are rejected.

## Safety
Tool calls light the Dynamic Island / bottom pill (`Agent controlling phone · <step> · Stop`) and an ongoing
notification with **Stop**. Any Stop (island, pill, notification, Paloma stop) revokes all leases, closes the
mesh listener and clears the indicator. Calls are serialized and refused while Paloma runs her own task.
