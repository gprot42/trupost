# Edison Mail and your data

Edison Mail is a popular free email app with features similar to the ones Trupost has: a unified inbox, packages
and travel picked out of your mail, one-tap unsubscribe. This page sets out, with sources, how Edison's business
model works and how Trupost differs. It is why Trupost exists.

Everything below comes from the sources linked, as they read when checked on **28 November 2026**. Policies and
listings change, so check the current versions before relying on this. This is not legal advice.

## Sources

| | Source | What it is |
|---|---|---|
| [1] | [Edison privacy policy](https://www.edisonmail.com/privacy) | Edison's own policy. The page shows the date 9/23/2026 (it doesn't say whether that is a revision date). Section numbers below refer to it. |
| [2] | [Edison Acquired by Yipit…](https://www.edisonmail.com/blog/edison-acquired-by-yipit-to-accelerate-mission-of-offering-independent-privacy-focused-email-products) | Edison's blog post announcing the acquisition. Dated "Sep 22" with no year. |
| [3] | [PitchBook: Edison profile](https://pitchbook.com/profiles/company/13431-79) | Gives the acquisition date as 23 September 2021. Secondary source. |
| [4] | [Motherboard (Vice), 10 Feb 2020: "How Big Companies Spy on Your Emails"](https://www.vice.com/en/article/free-email-apps-spying-on-you-edison-slice-cleanfox/) | Joseph Cox's report on email apps that sell data drawn from inboxes, Edison among them. |
| [5] | [MacRumors, 2 Jul 2018: "Some Third-Party Email Apps Let Employees Read User Emails"](https://www.macrumors.com/2018/07/02/third-party-email-apps-reading-user-emails/) | Summary of the Wall Street Journal's report "Tech's 'Dirty Secret': The App Developers Sifting Through Your Gmail". |
| [6] | [MacRumors, 16 May 2020: "Edison Mail Sync Bug Allowing Access to Other Users' Email Accounts"](https://www.macrumors.com/2020/05/16/edison-mail-sync-bug) | Report of the 2020 incident, with Edison's response. |
| [7] | [SecurityWeek, 18 May 2020: "Over 6,400 Edison Mail Users Hit by Security Bug in iOS App"](https://www.securityweek.com/over-6400-edison-mail-users-hit-security-bug-ios-app/) | Follow-up with Edison's figures. |
| [8] | [Edison on Google Play](https://play.google.com/store/apps/details?id=com.easilydo.mail) and its [data safety section](https://play.google.com/store/apps/datasafety?id=com.easilydo.mail) | Listed as "Email - Fast & Secure Mail" by Edison Software. |

## Edison processes your mail

- Connecting an account authorises Edison to "access and process email messages in those accounts" [1, §1].
- The policy names outside service providers for hosting, data storage and analytics, without naming them [1, §4].
  Data is encrypted in transit and at rest [1, §7] and may be kept "for as long as your account is active" [1, §5];
  no fixed retention period is given.
- The policy doesn't say whether notifications, the Assistant or sync between devices run through Edison's servers,
  or where sign-in tokens are kept.

## It turns commercial email into data products

- Edison processes the mail it collects "to identify those related to commercial activities" [1, §3]: purchases,
  subscriptions, travel, reservations, event tickets, boarding passes, promotions, bills and package shipments. The
  policy calls this Commercial Data.
- From it Edison makes De-identified Data and uses it "for a variety of commercial purposes" [1, §3].
- That data may go to Edison's affiliates, "including YipitData" [1, §4], and is provided to business subscribers
  with commercial products [1, §4]. The policy speaks of de-identified data "sold to our business subscribers" and
  says those subscribers are forbidden to re-identify it [1, §3].
- **Who YipitData is:** Edison announced it was "joining the Yipit family of products" [2]; PitchBook dates the
  acquisition to September 2021 [3]. So the research firm receiving the data owns Edison.
- **Earlier reporting:** in February 2020 Motherboard reported that Edison sold data products ("Edison Trends",
  "Trends Direct") to finance, travel and e-commerce clients, and found a J.P. Morgan document naming the "Edison
  Email App" as a source of consumer purchase metrics [4]. Edison didn't respond to Motherboard's questions.

## What you can opt out of, and what you can't

- **Manage Privacy** in the app's settings lets you stop Edison giving business subscribers de-identified data
  derived from your mail [1, §6].
- The opt-out covers that sharing only. The policy offers no way to stop the processing itself, and opting out
  doesn't "remove or otherwise affect" data already used [1, §6]. Manage Privacy also has a separate option to
  delete your email data.
- Residents of the EU, UK and Switzerland have the usual GDPR rights, including to object and to have data deleted
  [1, §10 and §16].
- The policy describes no mode in which mail stays on your phone only.

## Gmail accounts

- A section on Google user data, which applies "notwithstanding anything else" in the policy, says Edison won't
  transfer Gmail data to others unless that is necessary for its features, won't use it for advertising, and
  follows Google's API Services User Data Policy [1, §15].
- "These restrictions do not apply if you have created an App password" [1, §15]: a Gmail account added with an
  app password isn't covered.
- The policy doesn't explain how §15 fits with the Commercial Data processing in §3 and §4.

## What the Play Store listing says

Edison's data safety section [8] lists emails, purchase history (optional), app interactions, email address, user
IDs and device IDs as collected, and app interactions and crash logs as shared (for analytics). It doesn't mention
providing de-identified commercial data to business subscribers, which the privacy policy describes [1, §4]. The
two are reported here side by side; how Google's data safety categories apply to de-identified data is for Edison
and Google to explain.

## Past incidents

- **2018, people reading mail:** the Wall Street Journal reported that Edison employees had read emails from
  hundreds of users, with personal details redacted, to build a smart-reply feature. Users weren't asked
  specifically; Edison said its user agreement covered it [5].
- **May 2020, other people's mail:** an Edison iOS update briefly showed some users other people's email accounts,
  and let them send from them [6]. Edison reverted the update and said about 6,480 iOS users were potentially
  affected and that "credentials were not compromised" [7]. It shows the risk of any design in which a company's
  servers handle your mail.

## How Trupost is different

| | Edison Mail | Trupost |
|---|---|---|
| Who reads your email | The app, and Edison's processing for features and Commercial Data [1, §1, §3] | Only the app on your phone |
| Data from your mail sold or shared | De-identified data provided to YipitData and business subscribers [1, §3, §4]; opt-out covers sharing only [1, §6] | Never: there is no server of ours to send it to |
| Packages, travel and bills picked out of mail | Processed by Edison [1, §3] | Optional and off by default; worked out on the phone, and switching it off erases what was found |
| Sign-in tokens | Where they are kept isn't stated | Gmail with one-tap sign-in: held by Google Play services. Everything else: encrypted on the phone with a key in its secure hardware |
| Cloud backup | Not stated | Mail and tokens are excluded from Android cloud backup |
| Can you check? | Closed source | Open source under the MIT licence: anyone can read or audit the code |

## Not a copy of Edison

Trupost has its own name, branding, design and code, and uses none of Edison's code, artwork, icons, layouts or
wording. Some features overlap, because any modern email app has a unified inbox, snooze and undo send; the
README's feature list shows what Trupost does differently.
