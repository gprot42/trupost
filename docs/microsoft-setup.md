# Setting up Microsoft (Outlook / Microsoft 365) sign-in for development

Sign-in uses AppAuth with the authorization code flow and PKCE in a browser tab. There's no client secret, and the app never sees the password.

## 1. Register an app in Microsoft Entra
1. Go to <https://entra.microsoft.com> → **App registrations → New registration**.
2. Supported account types: **Accounts in any organizational directory and personal Microsoft accounts**.
3. Redirect URI: platform **Public client/native (mobile & desktop)**, value `io.github.gprot42.trupost.debug://oauth2redirect`. For release builds, add `io.github.gprot42.trupost://oauth2redirect`.
4. Under **API permissions**, add the Microsoft Graph delegated permissions `User.Read`, `Mail.ReadWrite`, `Mail.Send`, `MailboxSettings.ReadWrite` (out-of-office reply) and `offline_access`.

## 2. Give the build your client ID
Add the Application (client) ID to `local.properties`. That file isn't committed:

```properties
microsoft.clientId=00000000-0000-0000-0000-000000000000
```

Rebuild. If the client ID is missing, **Add account → Outlook** says sign-in isn't set up.

## Notes
- Microsoft IDs are requested as immutable (`Prefer: IdType="ImmutableId"`), so a message keeps its ID when moved. That's what makes archive and undo reliable.
- Inbox, Sent Items and Deleted Items are synced with delta queries. Archive moves to the well-known `archive` folder.
- Not yet verified against a real Microsoft account. The Graph code is tested against recorded-style responses only.
