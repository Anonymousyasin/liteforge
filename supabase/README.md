# LiteForge access keys · Supabase

Project: `liteforge` · ref `kxtwcyjlmujmymtobajj` · `ap-southeast-1`
URL: `https://kxtwcyjlmujmymtobajj.supabase.co`

## What runs where

- `schema.sql` creates `lf_config`, `lf_keys`, `lf_devices`, every RPC, RLS and grants.
  Run it in the Supabase SQL editor (or the Management API `database/query` endpoint).
  It is idempotent.
- The Android app talks only to `/rest/v1/rpc/*` with the publishable key. Tables are
  not readable by `anon`; each RPC is `security definer`.
- `SUPABASE_URL` and `SUPABASE_ANON_KEY` reach Gradle from environment variables or
  `-PSUPABASE_URL=... -PSUPABASE_ANON_KEY=...`. The GitHub workflow reads the
  `SUPABASE_URL` and `SUPABASE_ANON_KEY` repository secrets.

## Admin key

The admin key itself is never stored in this repo. Only its SHA-256 hash lives in
`lf_config.admin_hash`. To rotate it, run in the SQL editor:

```sql
update public.lf_config
set admin_hash = encode(digest('NEW-ADMIN-KEY', 'sha256'), 'hex')
where id = 1;
```

## RPC surface

| Function | Caller | Purpose |
| --- | --- | --- |
| `validate_access_key(p_key, p_hwid, p_model)` | app | binds device, activates expiry, returns `{ok, expires_at}` |
| `admin_list_keys(p_admin)` | admin panel | every key with device and status |
| `admin_stats(p_admin)` | admin panel | total / active / unused / expired / devices |
| `admin_create_key(p_admin, p_duration, p_device_limit, p_hwid, p_model, p_bulk)` | admin panel | 1 or 5 keys, optional pre-bind |
| `admin_delete_key(p_admin, p_key)` | admin panel | removes key and devices |
| `admin_reset_key(p_admin, p_key)` | admin panel | clears device binding and expiry |
| `admin_toggle_key(p_admin, p_key, p_active)` | admin panel | enable / disable |

## MCP

The hosted Supabase MCP server (`https://mcp.supabase.com/mcp`) is configured in
OpenCode's global config. Authorize it with `/mcps` → `supabase` when the session is
open in the desktop app.
