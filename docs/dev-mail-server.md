# Local IMAP/SMTP server for testing

A GreenMail server with fictional sample mail, so IMAP accounts can be tested on the emulator without a real mailbox.

```bash
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew :providers:imap:runDevMailServer --no-configuration-cache
```

It prints each folder's contents whenever they change, so you can confirm the app's actions on the server side.

In the app, go to **Add account → Other (IMAP)** and enter:

| Field | Value |
|---|---|
| Email | `dev@local.test` |
| Password | `dev-only-password` (test value, defined in `DevMailServer.kt`) |
| Incoming | `10.0.2.2`, port `3143`, security **None** |
| Outgoing | `10.0.2.2`, port `3025`, security **None** |

To inject new mail (for notifications, the screener, mute and block):

```bash
curl "http://localhost:8091/deliver?from=sam@new.test&name=Sam&subject=Hi&body=Hello"
```

Add `&inReplyTo=<first@club.test>` to reply into the sample climbing thread. The sample newsletter's unsubscribe address is `unsub@local.test`, and the log shows when it receives the request.

`10.0.2.2` is the emulator's address for this computer. Mail sent to `friend@local.test` is delivered locally, and the server log shows it arriving. Mail to any other address is accepted and dropped.

## Testing against Dovecot (CONDSTORE, QRESYNC, IDLE)

GreenMail doesn't support CONDSTORE or QRESYNC, so the fast sync path needs a real server. A throwaway
Dovecot runs in a container with the config in `tools/dovecot/dovecot.conf`: plain IMAP, any username,
password `dev-only-password` (test value), mail stored only inside the container.

```bash
podman machine start          # or Docker Desktop
podman run -d --name mail-dovecot -p 1143:143 \
  -v "$PWD/tools/dovecot/dovecot.conf:/etc/dovecot/dovecot.conf:ro" docker.io/dovecot/dovecot:2.3.21
```

Client tests (skipped unless `IMAP_IT_HOST` is set):

```bash
IMAP_IT_HOST=127.0.0.1 IMAP_IT_PORT=1143 IMAP_IT_PASSWORD=dev-only-password \
  ./gradlew :providers:imap:testDebugUnitTest --tests '*DovecotIntegrationTest'
```

In the app: add an IMAP account with `dev@local.test`, incoming `10.0.2.2` port `1143` security **None**,
outgoing `10.0.2.2` port `3025` (the GreenMail server above, which must also be running: Dovecot here has no
SMTP). `adb logcat -s ImapEngine` shows which sync path each folder took (`Full`, `Unchanged`,
`ChangedSince`, `CompareAll`) and when IDLE reports a change.

Remove it afterwards with `podman rm -f mail-dovecot`.

POP3 is on port `3110` (no encryption), for trying **Other (POP3)**: forward it with `adb reverse tcp:3110 tcp:3110`.
