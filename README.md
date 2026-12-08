# Mini Job Portal

A Java 17 local job portal. It uses the Java HTTP server and plain HTML, CSS, and JavaScript. No Tomcat, database, or Maven installation is needed.

## Run

In Eclipse, restart the saved **Run → External Tools → Run FirstRole** launcher and open http://127.0.0.1:8090/. From Windows outside Eclipse, double-click **run.cmd** in the project folder. The console shows when the server is ready.

## Demo

1. On the first run, copy the private setup code from the server console. Open **Set up admin** and create your own admin account. No default admin password is shipped. If you restart before setting up the admin, use the new code printed at startup.
2. Under **Admin workspace**, publish a job with a deadline. Leave the application URL blank to collect applications in Mini Job Portal. For a LinkedIn or company careers job, paste the exact HTTPS job link. Those candidates apply on the source site, and their submissions do not come back to Mini Job Portal.
3. Sign out. Select **Register** and create an applicant account using a test email. Passwords need at least eight characters, a letter, and a symbol.
4. Open a Mini Job Portal listing, enter a fictional name, attach a sample PDF of up to 2 MB, and submit. Mini Job Portal shows a reference and saves a delivery preview to its local outbox when live mail is not configured.
5. Sign out and back in as admin. Review the applicant's name, email and role under **Applications received in Mini Job Portal**, and download the PDF. Use separate browser profiles if you want admin and applicant tabs simultaneously.
6. Try the 7-day, 15-day, and calendar-month filters. Mini Job Portal refreshes its own listing status every 30 seconds, uses India Standard Time, and blocks expired submissions on the Java server. The linked site is the source of truth for outside listings.

## Live email with Gmail (no domain needed for this local demo)

1. Enable 2-Step Verification on the personal Google account that will send Mini Job Portal mail. Create a Google App Password for Mini Job Portal (https://myaccount.google.com/apppasswords). If unavailable, see https://support.google.com/accounts/answer/185833.
2. In Eclipse, go to **Run → External Tools → External Tools Configurations… → Program → Run FirstRole → Environment**. Add `FIRSTROLE_GMAIL_USER` with the sending Gmail address and `FIRSTROLE_GMAIL_APP_PASSWORD` with its Google App Password. Do not use the regular Google password or check in the Eclipse launch file. Do not share the app password.
3. Apply and restart **Run FirstRole**. The Console should show `Email delivery: Gmail`. The Gmail settings take precedence over Resend. Sign in to an existing unverified applicant account and click **Send code**; the applicant email can differ from the sending account. Test with an inbox you control.
4. If mail does not arrive, check Spam and the Eclipse Console. `SMTP 535` points to the Gmail sign-in credentials; use the selected Gmail account and its App Password. This is meant for a small demo, not bulk or production mail.

## Alternative: Live email with Resend

Add `FIRSTROLE_RESEND_KEY` and `FIRSTROLE_MAIL_FROM` to the Eclipse launcher's Environment tab, then restart. The first value is your Resend sending API key, and the second is a sender address authorized for your Resend account. Keep keys private; never commit launch configuration containing them. See https://resend.com/docs/api-reference/emails/send-email.

When both values are configured, applicants verify their registered email with a code before applying. Successful in-app submissions request a confirmation to that verified address. If the provider fails, the application still saves and the page says the email could not be sent. Confirmations never include résumé attachments. In the default local mode no email is sent; `data/mail-outbox.tsv` contains local previews (Base64URL-encoded columns, not encrypted).

## Forgot password

Only admins can select **Forgot admin password?**, enter their registered email, and request a one-time code. Applicants can still verify their email at registration, but they cannot reset their password themselves. The code expires after 10 minutes. After choosing a new password, sign in again; previous sessions for that account are signed out. Reset email requires the live mail settings above. Mini Job Portal also confirms in-app applications and job publishing on screen. With live mail enabled, it sends application receipts to verified applicants and publishing receipts to the posting admin. Mini Job Portal cannot confirm submissions on LinkedIn or company sites. Password-reset codes are never put in the local preview outbox.

## Files and data

- `MiniJobPortal.java`: routes, password hashing, sessions, job deadlines, validation, storage and email.
- `web/`: UI, filters, account forms and the admin view.
- `data/`: local accounts, jobs, mail previews and submissions. Keep private. Passwords use salted PBKDF2 hashes. Résumés are private files and can only be downloaded through a signed-in admin route. PDF validation checks format header and size, not malware. Use fictional data for your demo; this localhost app is not configured for public hosting or real applicant data.
