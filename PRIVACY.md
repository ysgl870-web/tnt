# TNT Privacy Notice

TNT performs its QQ hooks locally. The optional standalone TNT Cloud at
`https://ysgl.bot.cd/tnt-cloud/` is a separate service and is not required for
local module features.

## Optional cloud data

Cloud reporting is **off until the user explicitly enables it** in TNT's
"云端与更新" settings. When enabled, TNT submits only:

- the QQ number currently returned by the QQ runtime;
- the display nickname the user enters in TNT settings (TNT does not scrape a
  QQ profile nickname);
- a random installation/device identifier;
- TNT module version and foreground heartbeat status.

The standalone portal stores the QQ number as plain text in its SQLite database
and displays the full number to authenticated administrators, as described in
the portal deployment documentation. The display nickname and binding state
are also visible to administrators. This is not anonymized telemetry.

The stated purposes are user binding, duplicate/abuse control, online-user
counts, and troubleshooting release compatibility. QQ foreground presence is
inferred from application lifecycle heartbeats (every 60 seconds); a device
without a heartbeat for 180 seconds is treated as offline. This is **not**
Tencent's official account-presence status.

## Binding and verification

The client submits a binding request only after consent. The server returns a
one-time verification code and a device token. An administrator must manually
check the QQ contact that presents the code and approve the binding before it
is counted as an approved user. A QQ number reported by the client is not, by
itself, proof of ownership and this process is not Tencent OAuth or official
Tencent identity verification.

## Retention and control

Users can disable reporting or request removal of their cloud binding from TNT
settings. The cloud administrator can revoke or delete a binding. Removing a
binding deletes that device's stored QQ number, nickname, token hash, and
presence record from the portal database.

## Data not collected by this feature

This cloud feature does not request or upload chat messages, friend lists,
group membership, cookies, login credentials, message contents, contacts, or
location. Local TNT features continue to work when cloud reporting is disabled
or the cloud service is unavailable.

## Operator responsibilities

The portal operator can see the full QQ number and nickname. Keep the server
behind HTTPS, restrict access to `data/` and `storage/`, use a strong admin
password, keep the host and backups secure, and publish a contact route for
privacy requests. Do not expose the SQLite database or release storage through
the web server.
