# Dispatcher access (relay 1.22.0, cases 1.23.0)

Who may open the dispatcher dashboard, and how the operator controls it. The dispatcher itself is
still a **simulation**: a closed login does not make it an official system. Real use by an authority
needs an agreement and a legal basis first; until then the DEMO labels stay.

Code: `SafeFrame-Backend/src/dispatcher/accounts.ts`, `src/api/dispatcher-access-routes.ts`,
migration `0006_dispatcher_accounts.sql`. Tests: `test/dispatcher-access.test.ts`.

## How it works

1. **The operator creates an account** on `/admin` → „Diszpécserek": organization, name, e-mail.
   There is no registration. The relay answers with a setup link, shown once, valid for 72 hours.
2. **The person opens the link**, scans a QR code with an authenticator app and chooses a password
   (at least 12 characters). The link is used up.
3. **Every sign-in needs three things:** e-mail, password and the current six-digit code. A session
   lasts 8 hours.
4. **„Új link"** on `/admin` ends the person's sessions, password and authenticator at once and gives a new
   setup link (lost phone, forgotten password). **„Törlés"** removes the account; its log entries stay.

The family sees the **organization** as the sender of dispatcher messages, never the person's name.

## Who sees which case (relay 1.23.0)

- **New:** every account sees it, with name and position, so the right organization can take it.
- **Taken:** only accounts of the organization that took it. The others see that the case exists and who
  has it, nothing else. „Visszaadom" makes it new again.
- **Closed:** the organization that closed it, for 30 days after the last change.

People belong to the same organization when its name is the same on `/admin`.

## Rules in the code

- Every sign-in failure answers the same `401 unauthorized`; the log on `/admin` shows failed attempts
  on existing accounts.
- Ten failures from one address block it for 15 minutes. Wrong passwords never lock the account
  itself, so nobody can lock a dispatcher out by knowing the e-mail address. Five wrong codes after a
  right password do stop code guessing on that account for 15 minutes.
- A code works once. Setup and session tokens are stored only as SHA-256, passwords as scrypt,
  authenticator secrets sealed with `SF_DISPATCHER_BRIDGE_SECRET`.
- **Audit log:** accounts created / reset / deleted, setup, sign-in, failed sign-in, sign-out, first
  opening of each case and photo per session, message sent (without its text), case closed, family
  invite, family removed. An opened case is logged before its data is sent. Kept for one year.
- **One approved dispatcher:** `POST /families/:id/dispatcher` accepts only this relay's own bridge
  device (`403 dispatcher_not_approved` otherwise). Before 1.22.0 any registered device could be added.

## Settings

| Env | Meaning |
| --- | --- |
| `SF_DISPATCHER_DEMO` | `true` turns the dispatcher on (dashboard and bridge); otherwise everything answers 404 |
| `SF_DISPATCHER_BRIDGE_SECRET` | Required with it. Changing it also makes every authenticator secret unreadable (give everyone a new link), and from apps 4.3.0 it must never be lost: the dispatcher's key, sealed with it in the database, is built into the apps, so a new one needs an app update |
| `SF_DISPATCHER_HOSTS` | Hostnames the dashboard answers on through Cloudflare. The first goes into setup links. Empty = every hostname |
| `SF_DISPATCHER_RETENTION_DAYS` | Days a case is kept after its last change, default 30 |
| `SF_DISPATCHER_TOKEN` | Only for `scripts/demo-start.sh`: used with `SF_DEMO_MODE=true` **and** no database, ignored everywhere else |

`POST /api/dispatcher/bridge/join` (the parent app) and the witness page stay reachable on every hostname.

## Putting it live

1. Cloudflare: proxied CNAME `diszpecser` → the `safeframe` tunnel, and the hostname → `http://api:8080`
   above the `http_status:404` line (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Download page").
2. CT 133 `.env` (back it up first): add `SF_DISPATCHER_HOSTS=diszpecser.csg.technology`, delete
   `SF_DISPATCHER_TOKEN`.
3. Deploy the relay; the migration runs with it. The old shared token stops working at that moment.
4. Create the first account on `https://safeframe.csg.technology/admin`.

## Not solved yet

- **A crafted invite QR code can still get a family key.** The relay refuses a foreign dispatcher
  device, so such an attacker cannot read the mailbox, but the parent app accepts any `https` address
  in the invite and a link naming the real device with another key would send that key there. The relay's
  replacement (§12) is ready since 1.23.0; the hole closes when the apps use it and the invite is gone.
- The operator token itself is one shared secret without a second factor.
