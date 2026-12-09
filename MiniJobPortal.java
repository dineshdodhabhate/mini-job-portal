import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.Socket;
import javax.net.ssl.*;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URI;
import java.net.http.*;
import java.security.*;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

public class MiniJobPortal {
    // Dates are stored with each listing. The last date is inclusive in India time.
    static final ZoneId JOB_ZONE = ZoneId.of("Asia/Kolkata");

    record Job(String id, String title, String company, String location, String type,
               String skills, String description, LocalDate postedOn, LocalDate closesOn, String applyUrl) {
        Job(String id, String title, String company, String location, String type, String skills,
            String description, LocalDate postedOn, LocalDate closesOn) {
            this(id, title, company, location, type, skills, description, postedOn, closesOn, "");
        }
        String source() {
            if (applyUrl.isEmpty()) return "Mini Job Portal";
            String host = URI.create(applyUrl).getHost().toLowerCase(Locale.ROOT);
            return host.equals("linkedin.com") || host.endsWith(".linkedin.com") ? "LinkedIn" : "Company careers";
        }
        boolean isOpen(LocalDate today) {
            return !today.isBefore(postedOn) && !today.isAfter(closesOn);
        }
    }

    static final List<Job> JOBS = new ArrayList<>(List.of(
        new Job("java", "Junior Java Developer", "Cedar Labs", "Bengaluru", "Full-time",
            "Java, OOP, Git", "Build and test small Java features alongside a developer mentor.",
            LocalDate.parse("2026-12-06"), LocalDate.parse("2026-12-20")),
        new Job("web", "Frontend Developer Intern", "Paperbird Studio", "Remote", "Internship",
            "HTML, CSS, JavaScript", "Turn wireframes into responsive pages and test forms on mobile.",
            LocalDate.parse("2026-11-28"), LocalDate.parse("2026-12-15")),
        new Job("qa", "QA Trainee", "Harbor Systems", "Hyderabad", "Full-time",
            "Testing, Documentation", "Write test cases, reproduce bugs, and verify fixes with the development team.",
            LocalDate.parse("2026-11-14"), LocalDate.parse("2026-12-06"))
    ));
    static final Path DATA = Path.of("data"), APPLICATIONS = DATA.resolve("applications.tsv");
    static final Path USERS_FILE = DATA.resolve("accounts.tsv"), JOBS_FILE = DATA.resolve("jobs.tsv");
    static final SecureRandom RANDOM = new SecureRandom();
    static final byte[] DUMMY_SALT = new byte[16];
    static final int MAX_RESUME = 2 * 1024 * 1024;
    static final String MAIL_KEY = System.getenv("FIRSTROLE_RESEND_KEY");
    static final String MAIL_FROM = System.getenv("FIRSTROLE_MAIL_FROM");
    static final String GMAIL_USER = System.getenv().getOrDefault("FIRSTROLE_GMAIL_USER", "").strip();
    static final String GMAIL_APP_PASSWORD = System.getenv()
        .getOrDefault("FIRSTROLE_GMAIL_APP_PASSWORD", "").replaceAll("\\s+", "");
    static final boolean GMAIL_SELECTED = !GMAIL_USER.isEmpty() || !GMAIL_APP_PASSWORD.isEmpty();
    static final boolean GMAIL_READY = smtpAddress(GMAIL_USER)
        && (GMAIL_USER.toLowerCase(Locale.ROOT).endsWith("@gmail.com")
            || GMAIL_USER.toLowerCase(Locale.ROOT).endsWith("@googlemail.com"))
        && GMAIL_APP_PASSWORD.matches("[A-Za-z]{16}");
    static final boolean LIVE_MAIL = GMAIL_SELECTED ? GMAIL_READY
        : MAIL_KEY != null && !MAIL_KEY.isBlank() && MAIL_FROM != null && !MAIL_FROM.isBlank();
    // Optional test sender for admin recovery only; does not enable applicant email verification.
    static final String ADMIN_RESET_KEY = System.getenv().getOrDefault("FIRSTROLE_ADMIN_RESET_RESEND_KEY", "").strip();
    static final boolean RESET_MAIL = LIVE_MAIL || !ADMIN_RESET_KEY.isEmpty();
    static final HttpClient MAIL_CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    record Account(String email, String role, String salt, String hash, boolean verified) { }
    record Session(String email, Instant expires) { }
    record Verification(String code, Instant expires, int attempts) { }
    record PasswordReset(byte[] digest, Instant expires, int attempts) { }
    record Attempt(int count, Instant expires) { }
    static final Map<String, Account> USERS = new HashMap<>();
    static final Map<String, Session> SESSIONS = new ConcurrentHashMap<>();
    static final Map<String, Verification> CODES = new HashMap<>();
    static final Map<String, PasswordReset> RESETS = new HashMap<>();
    static final Map<String, Attempt> ATTEMPTS = new HashMap<>();
    static String adminCode;

    public static void main(String[] args) throws IOException {
        loadData();
        if (USERS.values().stream().noneMatch(a -> a.role().equals("admin"))) {
            adminCode = randomToken();
            System.out.println("First-time admin setup code (keep private): " + adminCode);
        }
        int port = Integer.parseInt(args.length == 0 ? System.getenv().getOrDefault("PORT", "8090") : args[0]);
        String bindAddress = System.getenv("RAILWAY_ENVIRONMENT_ID") == null ? "127.0.0.1" : "0.0.0.0";
        HttpServer server = HttpServer.create(new InetSocketAddress(bindAddress, port), 0);
        server.createContext("/", MiniJobPortal::route);
        server.start();
        System.out.println("Mini Job Portal: http://127.0.0.1:" + server.getAddress().getPort() + "/");
        System.out.println("Email delivery: " + (GMAIL_SELECTED ? (GMAIL_READY ? "Gmail" : "Gmail settings incomplete or invalid")
            : (LIVE_MAIL ? "Resend" : "local demo only")));
        if (!LIVE_MAIL && RESET_MAIL) System.out.println("Admin reset email: Resend (admin only)");
        System.out.println("Keep this window open. Press Ctrl+C to stop.");
    }

    static void route(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            String host = exchange.getRequestHeaders().getFirst("Host");
            int port = exchange.getLocalAddress().getPort();
            if (!("127.0.0.1:" + port).equalsIgnoreCase(host) && !("localhost:" + port).equalsIgnoreCase(host)
                    && !(host != null && host.equalsIgnoreCase(System.getenv("RAILWAY_PUBLIC_DOMAIN")))) {
                send(exchange, 403, "text/plain", "Open Mini Job Portal using its localhost address.");
                return;
            }

            if (method.equals("POST") && path.startsWith("/api/")) {
                // A plain cross-site form cannot send this header; no CORS access is granted.
                if (!"1".equals(exchange.getRequestHeaders().getFirst("X-FirstRole"))) {
                    send(exchange, 403, "text/plain", "Open Mini Job Portal and submit from its page.");
                    return;
                }
                try {
                    Map<String,String> fields = readForm(exchange, path.equals("/api/applications") ? 4_200_000 : 12_000);
                    switch (path) {
                        case "/api/register" -> register(exchange, fields, false);
                        case "/api/setup-admin" -> register(exchange, fields, true);
                        case "/api/login" -> login(exchange, fields);
                        case "/api/logout" -> logout(exchange);
                        case "/api/verify" -> verify(exchange, fields);
                        case "/api/password/forgot" -> requestPasswordReset(exchange, fields);
                        case "/api/password/reset" -> finishPasswordReset(exchange, fields);
                        case "/api/jobs" -> postJob(exchange, fields);
                        case "/api/applications" -> apply(exchange, fields);
                        default -> send(exchange, 404, "text/plain", "Not found.");
                    }
                } catch (IllegalArgumentException ex) {
                    send(exchange, 400, "text/plain", "Invalid form data or date.");
                } catch (IOException ex) {
                    System.err.println("Mini Job Portal could not complete a write.");
                    send(exchange, 500, "text/plain", "Could not complete this request. Check the server console.");
                }
                return;
            }
            if (!method.equals("GET")) {
                exchange.getResponseHeaders().set("Allow", "GET");
                send(exchange, 405, "text/plain", "Use GET.");
                return;
            }
            if (path.equals("/api/admin/applications") || path.startsWith("/api/admin/resumes/")) {
                adminReview(exchange, path);
                return;
            }
            switch (path) {
                case "/" -> serve(exchange, "index.html", "text/html");
                case "/style.css" -> serve(exchange, "style.css", "text/css");
                case "/app.js" -> serve(exchange, "app.js", "application/javascript");
                case "/api/jobs" -> send(exchange, 200, "application/json", jobsJson());
                case "/api/session" -> send(exchange, 200, "application/json", sessionJson(exchange));
                default -> send(exchange, 404, "text/plain", "Not found.");
            }
        }
    }

    static Map<String,String> readForm(HttpExchange exchange, int limit) throws IOException {
        String type = exchange.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")) {
            throw new IllegalArgumentException("Wrong request format");
        }
        byte[] data = exchange.getRequestBody().readNBytes(limit + 1);
        if (data.length > limit) throw new IllegalArgumentException("Form too large");
        return data.length == 0 ? new HashMap<>() : parseForm(new String(data, StandardCharsets.UTF_8));
    }

    static void apply(HttpExchange ex, Map<String,String> f) throws IOException {
        Account account = current(ex);
        if (account == null || !account.role().equals("applicant")) {
            send(ex, 403, "text/plain", "Sign in with your applicant account to apply.");
            return;
        }
        if (LIVE_MAIL && !account.verified()) {
            send(ex, 403, "text/plain", "Verify your registered email before applying.");
            return;
        }
        String id = f.getOrDefault("jobId", "");
        String name = f.getOrDefault("name", "").strip();
        Job job = JOBS.stream().filter(item -> item.id().equals(id)).findFirst().orElse(null);
        if (job == null) { send(ex, 400, "text/plain", "Choose a listed job."); return; }
        if (!job.applyUrl().isEmpty()) {
            send(ex, 400, "text/plain", "Apply directly on the source website for this listing."); return;
        }
        if (!job.isOpen(LocalDate.now(JOB_ZONE))) {
            send(ex, 409, "text/plain", "Applications are closed for this role."); return;
        }
        if (!validText(name, 2, 80)) {
            send(ex, 400, "text/plain", "Enter your full name."); return;
        }
        byte[] pdf;
        try { pdf = Base64.getUrlDecoder().decode(f.getOrDefault("resume", "")); }
        catch (IllegalArgumentException ex2) { pdf = new byte[0]; }
        if (pdf.length < 8 || pdf.length > MAX_RESUME ||
            !new String(pdf, 0, 5, StandardCharsets.US_ASCII).equals("%PDF-")) {
            send(ex, 400, "text/plain", "Upload a PDF résumé no larger than 2 MB."); return;
        }
        String reference = UUID.randomUUID().toString();
        if (!save(id, name, account.email(), reference, pdf)) {
            send(ex, 409, "text/plain", "You already applied for this job."); return;
        }
        String body = "Hello " + name + ",\n\nYour Mini Job Portal application for " + job.title()
            + " at " + job.company() + " was successfully submitted.\nReference: " + reference + "\n\nFirstRole";
        String update;
        try {
            sendMail(account.email(), "Mini Job Portal application received", body, reference);
            update = LIVE_MAIL ? " Confirmation email accepted for delivery." : " Confirmation saved to the local outbox.";
        } catch (IOException failure) {
            update = " The confirmation email could not be sent. You do not need to apply again.";
        }
        send(ex, 201, "text/plain", "Application submitted. Reference: " + reference + "." + update);
    }

    static boolean validText(String value, int min, int max) {
        return value.length() >= min && value.length() <= max && value.chars().noneMatch(Character::isISOControl);
    }

    static boolean validPassword(String p) {
        return p.length() >= 8 && p.length() <= 128 && p.chars().noneMatch(Character::isISOControl)
            && p.chars().anyMatch(Character::isLetter)
            && p.chars().anyMatch(c -> !Character.isLetterOrDigit(c) && !Character.isWhitespace(c));
    }

    static boolean rateLimited(String bucket, int max) {
        Instant now = Instant.now();
        ATTEMPTS.values().removeIf(attempt -> !attempt.expires().isAfter(now));
        Attempt old = ATTEMPTS.get(bucket);
        int n = old == null ? 1 : old.count() + 1;
        if (n > max) return true;
        ATTEMPTS.put(bucket, new Attempt(n, old == null ? now.plusSeconds(300) : old.expires()));
        return false;
    }

    static void register(HttpExchange ex, Map<String,String> f, boolean admin) throws IOException {
        if (rateLimited(admin ? "admin-setup" : "register", 12)) {
            send(ex, 429, "text/plain", "Too many attempts. Wait a few minutes."); return;
        }
        if (admin && (adminCode == null || !MessageDigest.isEqual(adminCode.getBytes(StandardCharsets.UTF_8),
                f.getOrDefault("adminCode", "").getBytes(StandardCharsets.UTF_8)))) {
            send(ex, 403, "text/plain", "Admin setup is unavailable or the setup code is incorrect."); return;
        }
        String email = f.getOrDefault("email", "").strip().toLowerCase(Locale.ROOT);
        String pass = f.getOrDefault("password", "");
        if (!validEmail(email) || !validPassword(pass)) {
            send(ex, 400, "text/plain", "Enter a valid email and a password of 8 or more characters with a letter and a symbol."); return;
        }
        if (USERS.containsKey(email)) {
            send(ex, 409, "text/plain", "That email is already registered."); return;
        }
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        Account a = new Account(email, admin ? "admin" : "applicant", encode(salt), encode(passwordHash(pass, salt)), admin);
        writeAccount(a);
        USERS.put(email, a);
        if (admin) adminCode = null;
        startSession(ex, email);
        String info = "Account created.";
        if (!admin && LIVE_MAIL) {
            try { issueCode(a); info += " A verification code was requested for your email."; }
            catch (IOException fail) { info += " The verification email could not be sent. Use Send code to retry."; }
        }
        send(ex, 201, "text/plain", info);
    }

    static void login(HttpExchange ex, Map<String,String> f) throws IOException {
        if (rateLimited("login", 30)) {
            send(ex, 429, "text/plain", "Too many attempts. Wait a few minutes."); return;
        }
        Account a = USERS.get(f.getOrDefault("email", "").strip().toLowerCase(Locale.ROOT));
        String pass = f.getOrDefault("password", "");
        if (pass.length() > 128) { send(ex, 401, "text/plain", "Email or password was incorrect."); return; }
        byte[] digest = passwordHash(pass, a == null ? DUMMY_SALT : Base64.getUrlDecoder().decode(a.salt()));
        if (a == null || !MessageDigest.isEqual(digest, Base64.getUrlDecoder().decode(a.hash()))) {
            send(ex, 401, "text/plain", "Email or password was incorrect."); return;
        }
        startSession(ex, a.email());
        send(ex, 200, "text/plain", "Signed in.");
    }


    static void requestPasswordReset(HttpExchange ex, Map<String,String> f) throws IOException {
        if (!RESET_MAIL) {
            send(ex, 503, "text/plain", "Password reset email is not configured. Contact the Mini Job Portal administrator.");
            return;
        }
        String email = f.getOrDefault("email", "").strip().toLowerCase(Locale.ROOT);
        String message = "If an admin account exists for that email, a reset code will arrive shortly. Use the latest code within 10 minutes.";
        Instant now = Instant.now();
        RESETS.values().removeIf(reset -> !reset.expires().isAfter(now));
        Account account = USERS.get(email);
        if (validEmail(email) && !rateLimited("reset-send-total", 20)
                && !rateLimited("reset-send:" + email, 2) && account != null && account.role().equals("admin")) {
            String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
            try {
                sendResetMail(email, "Reset your Mini Job Portal password",
                    "Your one-time Mini Job Portal password reset code:\n\n" + code
                    + "\n\nIt expires in 10 minutes. Ignore this message if you did not request it.",
                    UUID.randomUUID().toString());
                RESETS.put(email, new PasswordReset(resetDigest(code), Instant.now().plusSeconds(600), 0));
            } catch (IOException failure) {
                System.err.println("Mini Job Portal could not send a password reset email.");
            }
        }
        // Do not reveal whether an account is registered.
        send(ex, 200, "text/plain", message);
    }

    static void finishPasswordReset(HttpExchange ex, Map<String,String> f) throws IOException {
        String email = f.getOrDefault("email", "").strip().toLowerCase(Locale.ROOT);
        String code = f.getOrDefault("code", "").strip();
        String password = f.getOrDefault("password", "");
        if (rateLimited("reset-finish-total", 40)) {
            send(ex, 429, "text/plain", "Too many attempts. Wait a few minutes."); return;
        }
        PasswordReset reset = RESETS.get(email);
        Account old = USERS.get(email);
        if (!RESET_MAIL || old == null || !old.role().equals("admin") || reset == null || !reset.expires().isAfter(Instant.now())
                || reset.attempts() >= 5) {
            send(ex, 400, "text/plain", "This reset code is invalid or expired. Request a new one."); return;
        }
        if (code.length() != 6 || !MessageDigest.isEqual(resetDigest(code), reset.digest())) {
            RESETS.put(email, new PasswordReset(reset.digest(), reset.expires(), reset.attempts() + 1));
            send(ex, 400, "text/plain", "This reset code is invalid or expired. Request a new one."); return;
        }
        if (!validPassword(password)) {
            send(ex, 400, "text/plain", "Use at least 8 characters, including a letter and a symbol."); return;
        }
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        Account updated = new Account(email, old.role(), encode(salt),
            encode(passwordHash(password, salt)), old.verified());
        writeAccount(updated);
        USERS.put(email, updated);
        RESETS.remove(email);
        CODES.remove(email);
        SESSIONS.values().removeIf(s -> s.email().equals(email));
        send(ex, 200, "text/plain", "Password reset. Sign in with your new password.");
    }

    static byte[] resetDigest(String code) {
        try { return MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    static void logout(HttpExchange ex) throws IOException {
        SESSIONS.remove(cookie(ex));
        ex.getResponseHeaders().add("Set-Cookie", "FRSID=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0");
        send(ex, 200, "text/plain", "Signed out.");
    }

    static String cookie(HttpExchange ex) {
        String header = ex.getRequestHeaders().getFirst("Cookie");
        if (header != null) for (String part : header.split(";")) {
            String value = part.strip();
            if (value.startsWith("FRSID=")) return value.substring(6);
        }
        return "";
    }

    static void startSession(HttpExchange ex, String email) {
        SESSIONS.remove(cookie(ex));
        SESSIONS.values().removeIf(s -> s.expires().isBefore(Instant.now()));
        String id = randomToken();
        SESSIONS.put(id, new Session(email, Instant.now().plusSeconds(3600)));
        ex.getResponseHeaders().add("Set-Cookie", "FRSID=" + id + "; Path=/; HttpOnly; SameSite=Strict; Max-Age=3600");
    }

    static Account current(HttpExchange ex) {
        Session s = SESSIONS.get(cookie(ex));
        return s == null || !s.expires().isAfter(Instant.now()) ? null : USERS.get(s.email());
    }

    static String sessionJson(HttpExchange ex) {
        Account a = current(ex);
        return "{" + field("role", a == null ? "" : a.role()) + "," + field("email", a == null ? "" : a.email())
            + ",\"needsAdmin\":" + (adminCode != null)
            + ",\"verifyEmail\":" + (a != null && a.role().equals("applicant") && LIVE_MAIL && !a.verified()) + "}";
    }

    static String randomToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return encode(bytes);
    }

    static byte[] passwordHash(String password, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 600_000, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
        finally { spec.clearPassword(); }
    }

    static void issueCode(Account a) throws IOException {
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        sendMail(a.email(), "Mini Job Portal email verification",
            "Your Mini Job Portal verification code is " + code + ". It expires in 10 minutes.", UUID.randomUUID().toString());
        CODES.put(a.email(), new Verification(code, Instant.now().plusSeconds(600), 0));
    }

    static void verify(HttpExchange ex, Map<String,String> f) throws IOException {
        Account a = current(ex);
        if (!LIVE_MAIL || a == null || a.verified() || !a.role().equals("applicant")) {
            send(ex, 403, "text/plain", "Email verification is not required for this session."); return;
        }
        String code = f.getOrDefault("code", "");
        Verification pending = CODES.get(a.email());
        if (code.isEmpty()) {
            if (rateLimited("mail:" + a.email(), 2) || rateLimited("mail-total", 20)) {
                send(ex, 429, "text/plain", "Wait a few minutes before requesting another code."); return;
            }
            issueCode(a);
            send(ex, 200, "text/plain", "Verification email requested.");
            return;
        }
        if (pending == null || !pending.expires().isAfter(Instant.now()) || pending.attempts() >= 5) {
            send(ex, 400, "text/plain", "Request a new verification code."); return;
        }
        if (!MessageDigest.isEqual(code.getBytes(StandardCharsets.UTF_8), pending.code().getBytes(StandardCharsets.UTF_8))) {
            CODES.put(a.email(), new Verification(pending.code(), pending.expires(), pending.attempts() + 1));
            send(ex, 400, "text/plain", "That code is incorrect."); return;
        }
        Account verified = new Account(a.email(), a.role(), a.salt(), a.hash(), true);
        writeAccount(verified);
        USERS.put(a.email(), verified);
        CODES.remove(a.email());
        send(ex, 200, "text/plain", "Email verified. You can now apply.");
    }

    static void postJob(HttpExchange ex, Map<String,String> f) throws IOException {
        Account a = current(ex);
        if (a == null || !a.role().equals("admin")) {
            send(ex, 403, "text/plain", "Only the admin can post jobs."); return;
        }
        String[] keys = {"title", "company", "location", "type", "skills", "description"};
        int[] limits = {100, 100, 80, 30, 160, 1000};
        String[] v = new String[keys.length];
        for (int i = 0; i < keys.length; i++) {
            v[i] = f.getOrDefault(keys[i], "").strip();
            if (!validText(v[i], 1, limits[i])) {
                send(ex, 400, "text/plain", "Check the job fields."); return;
            }
        }
        LocalDate today = LocalDate.now(JOB_ZONE);
        LocalDate deadline, posted;
        try {
            deadline = LocalDate.parse(f.getOrDefault("closesOn", ""));
            String date = f.getOrDefault("postedOn", "");
            posted = date.isEmpty() ? today : LocalDate.parse(date);
        }
        catch (DateTimeParseException bad) { throw new IllegalArgumentException(bad); }
        if (posted.isAfter(today) || posted.isBefore(today.minusYears(2))
                || deadline.isBefore(today) || deadline.isAfter(today.plusYears(2))) {
            send(ex, 400, "text/plain", "Check the dates: posting cannot be in the future, and the deadline cannot be in the past."); return;
        }
        String link = f.getOrDefault("applyUrl", "").strip();
        if (!link.isEmpty()) {
            URI uri = URI.create(link);
            if (link.length() > 2000 || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || !uri.getHost().contains(".")) {
                send(ex, 400, "text/plain", "Enter a full HTTPS link to the application page."); return;
            }
            link = uri.toASCIIString();
        }
        Job job = new Job(UUID.randomUUID().toString(), v[0], v[1], v[2], v[3], v[4], v[5], posted, deadline, link);
        append(JOBS_FILE, columns(job.id(), job.title(), job.company(), job.location(), job.type(),
            job.skills(), job.description(), job.postedOn().toString(), job.closesOn().toString(), job.applyUrl()));
        JOBS.add(job);
        String notice = "Job published successfully: " + job.title() + ".";
        if (LIVE_MAIL) try {
            sendMail(a.email(), "Mini Job Portal job published",
                job.title() + " at " + job.company() + " is now published in Mini Job Portal.", UUID.randomUUID().toString());
            notice += " Confirmation email accepted for delivery.";
        } catch (IOException failure) {
            notice += " The confirmation email could not be sent.";
        }
        send(ex, 201, "text/plain", notice);
    }

    static void adminReview(HttpExchange ex, String path) throws IOException {
        Account a = current(ex);
        if (a == null || !a.role().equals("admin")) {
            send(ex, 403, "text/plain", "Only the admin can view applications.");
            return;
        }
        if (path.equals("/api/admin/applications")) {
            List<String> records = new ArrayList<>();
            Map<String,String> titles = new HashMap<>();
            for (Job j : JOBS) titles.put(j.id(), j.title());
            if (Files.exists(APPLICATIONS)) try (var rows = Files.lines(APPLICATIONS)) {
                rows.map(row -> row.split("\t", -1)).filter(v -> v.length >= 4).forEach(v -> {
                    records.add("{" + field("submitted", v[0]) + "," + field("job", titles.getOrDefault(v[1], v[1]))
                        + "," + field("name", v[2]) + "," + field("email", v[3])
                        + "," + field("resumeId", v.length >= 6 ? v[4] : "") + "}");
                });
            }
            Collections.reverse(records);
            send(ex, 200, "application/json", "[" + String.join(",", records) + "]");
            return;
        }
        String name = path.substring("/api/admin/resumes/".length());
        try {
            if (!UUID.fromString(name).toString().equals(name)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException bad) {
            send(ex, 404, "text/plain", "Résumé not found."); return;
        }
        Path pdf = DATA.resolve("resumes").resolve(name + ".pdf");
        if (!Files.isRegularFile(pdf) || Files.size(pdf) > MAX_RESUME) {
            send(ex, 404, "text/plain", "Résumé not found."); return;
        }
        byte[] bytes = Files.readAllBytes(pdf);
        ex.getResponseHeaders().set("Content-Type", "application/octet-stream");
        ex.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"resume-" + name + ".pdf\"");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(200, bytes.length);
        ex.getResponseBody().write(bytes);
    }


    static void sendGmail(String to, String subject, String body) throws IOException {
        final String host = "smtp.gmail.com";
        try (Socket connection = new Socket()) {
            connection.connect(new InetSocketAddress(host, 465), 5_000);
            connection.setSoTimeout(8_000);
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket tls = (SSLSocket) factory.createSocket(connection, host, 465, true)) {
                SSLParameters parameters = tls.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                tls.setSSLParameters(parameters);
                tls.setSoTimeout(8_000);
                tls.startHandshake();
                var in = new BufferedReader(new InputStreamReader(tls.getInputStream(), StandardCharsets.US_ASCII));
                var out = new BufferedWriter(new OutputStreamWriter(tls.getOutputStream(), StandardCharsets.US_ASCII));
                smtpConversation(in, out, GMAIL_USER, GMAIL_APP_PASSWORD, to, subject, body);
            }
        }
    }

    static boolean smtpAddress(String address) {
        return validEmail(address) && address.matches("[A-Za-z0-9.!#$%&'*+/=?^_{}|~-]+@[A-Za-z0-9.-]+");
    }

    static void smtpConversation(BufferedReader in, BufferedWriter out, String from, String secret,
                                 String to, String subject, String body) throws IOException {
        if (!smtpAddress(from) || !smtpAddress(to)) throw new IOException("Unsupported email address.");
        smtpExpect(in, 220);
        smtpWrite(out, "EHLO localhost");
        smtpExpect(in, 250);
        String auth = Base64.getEncoder().encodeToString(("\0" + from + "\0" + secret).getBytes(StandardCharsets.UTF_8));
        smtpWrite(out, "AUTH PLAIN " + auth);
        int authReply = smtpReply(in);
        if (authReply == 334) {
            smtpWrite(out, auth);
            smtpExpect(in, 235);
        } else if (authReply != 235) {
            throw new IOException("Gmail authentication failed (SMTP " + authReply + ").");
        }
        smtpWrite(out, "MAIL FROM:<" + from + ">");
        smtpExpect(in, 250);
        smtpWrite(out, "RCPT TO:<" + to + ">");
        smtpExpect(in, 250, 251);
        smtpWrite(out, "DATA");
        smtpExpect(in, 354);
        String subject64 = Base64.getEncoder().encodeToString(subject.getBytes(StandardCharsets.UTF_8));
        String body64 = Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII))
            .encodeToString(body.getBytes(StandardCharsets.UTF_8));
        smtpWrite(out, "From: Mini Job Portal <" + from + ">\r\nTo: <" + to
            + ">\r\nSubject: =?UTF-8?B?" + subject64 + "?=\r\nMIME-Version: 1.0\r\n"
            + "Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" + body64 + "\r\n.");
        smtpExpect(in, 250);
        // The message is already queued. A connection ending here does not undo the send.
        try { smtpWrite(out, "QUIT"); } catch (IOException ignored) { }
    }

    static void smtpWrite(BufferedWriter out, String command) throws IOException {
        out.write(command);
        out.write("\r\n");
        out.flush();
    }

    static int smtpReply(BufferedReader in) throws IOException {
        for (int i = 0; i < 50; i++) {
            String line = in.readLine();
            if (line == null || !line.matches("[0-9]{3}([ -].*)?")) throw new IOException("Invalid Gmail response.");
            if (line.length() == 3 || line.charAt(3) == ' ') return Integer.parseInt(line.substring(0, 3));
        }
        throw new IOException("Gmail response exceeded the line limit.");
    }

    static void smtpExpect(BufferedReader in, int... accepted) throws IOException {
        int response = smtpReply(in);
        for (int code : accepted) if (response == code) return;
        throw new IOException("Gmail rejected the request (SMTP " + response + ").");
    }

    static void sendResetMail(String to, String subject, String body, String ref) throws IOException {
        if (LIVE_MAIL) {
            sendMail(to, subject, body, ref);
        } else if (!ADMIN_RESET_KEY.isEmpty()) {
            sendResend(to, subject, body, ref, ADMIN_RESET_KEY, "onboarding@resend.dev");
        } else {
            throw new IOException("Admin reset email is not configured");
        }
    }
    static void sendMail(String to, String subject, String body, String ref) throws IOException {
        if (GMAIL_READY) {
            try { sendGmail(to, subject, body); }
            catch (IOException failure) {
                // Print only a safe numeric code, never credentials, recipients, or mail contents.
                String detail = failure.getMessage();
                var match = java.util.regex.Pattern.compile("SMTP ([0-9]{3})").matcher(detail == null ? "" : detail);
                System.err.println(match.find() ? "Mini Job Portal Gmail error: SMTP " + match.group(1)
                    : "Mini Job Portal Gmail error: check the connection and settings.");
                throw failure;
            }
            return;
        }
        if (!LIVE_MAIL) {
            append(DATA.resolve("mail-outbox.tsv"), columns(Instant.now().toString(), to, subject, body));
            return;
        }
        sendResend(to, subject, body, ref, MAIL_KEY, MAIL_FROM);
    }
    static void sendResend(String to, String subject, String body, String ref, String key, String from) throws IOException {
        String json = "{" + field("from", from) + ",\"to\":[\"" + escape(to) + "\"],"
            + field("subject", subject) + "," + field("text", body) + "}";
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.resend.com/emails"))
            .timeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + key)
            .header("Content-Type", "application/json").header("Idempotency-Key", ref)
            .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        try {
            int status = MAIL_CLIENT.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status < 200 || status >= 300) throw new IOException("Mail provider declined the request");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Email request was interrupted", e);
        }
    }

    static String encode(byte[] bytes) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    static String columns(String... values) {
        return Arrays.stream(values).map(v -> encode(v.getBytes(StandardCharsets.UTF_8))).collect(Collectors.joining("\t"));
    }
    static String[] decodeRow(String row) {
        return Arrays.stream(row.split("\t", -1))
            .map(v -> new String(Base64.getUrlDecoder().decode(v), StandardCharsets.UTF_8)).toArray(String[]::new);
    }
    static void append(Path file, String row) throws IOException {
        Files.createDirectories(DATA);
        Files.writeString(file, row + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
    static void writeAccount(Account a) throws IOException {
        append(USERS_FILE, columns(a.email(), a.role(), a.salt(), a.hash(), Boolean.toString(a.verified())));
    }
    static void loadData() throws IOException {
        if (Files.exists(USERS_FILE)) for (String row : Files.readAllLines(USERS_FILE)) {
            if (row.isBlank()) continue;
            String[] v = decodeRow(row);
            USERS.put(v[0], new Account(v[0], v[1], v[2], v[3], Boolean.parseBoolean(v[4])));
        }
        if (Files.exists(JOBS_FILE)) for (String row : Files.readAllLines(JOBS_FILE)) {
            if (row.isBlank()) continue;
            String[] v = decodeRow(row);
            JOBS.add(new Job(v[0], v[1], v[2], v[3], v[4], v[5], v[6], LocalDate.parse(v[7]), LocalDate.parse(v[8]), v.length >= 10 ? v[9] : ""));
        }
    }

    static boolean validEmail(String email) {
        if (email.length() > 120 || email.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) return false;
        int at = email.indexOf('@');
        int dot = email.lastIndexOf('.');
        return at > 0 && at == email.lastIndexOf('@') && dot > at + 1 && dot < email.length() - 1;
    }

    static Map<String, String> parseForm(String body) {
        Map<String, String> fields = new HashMap<>();
        for (String pair : body.split("&")) {
            int equals = pair.indexOf('=');
            if (equals < 0) throw new IllegalArgumentException("Malformed field");
            String key = URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8);
            String value = URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8);
            if (fields.putIfAbsent(key, value) != null) throw new IllegalArgumentException("Duplicate field");
        }
        return fields;
    }

    // synchronized keeps the duplicate check and append together in this server process.
    static synchronized boolean save(String id, String name, String email, String ref, byte[] pdf) throws IOException {
        Files.createDirectories(APPLICATIONS.getParent());
        if (Files.exists(APPLICATIONS)) {
            try (var rows = Files.lines(APPLICATIONS)) {
                boolean duplicate = rows.map(row -> row.split("\t", -1))
                    .anyMatch(cols -> cols.length >= 4 && cols[1].equals(id)
                        && cols[3].equalsIgnoreCase(email));
                if (duplicate) return false;
            }
        }
        Path dir = Files.createDirectories(DATA.resolve("resumes"));
        Path target = dir.resolve(ref + ".pdf");
        Files.write(target, pdf, StandardOpenOption.CREATE_NEW);
        try {
            append(APPLICATIONS, Instant.now() + "\t" + id + "\t" + name + "\t" + email + "\t" + ref + "\t" + target.getFileName());
        } catch (IOException failed) {
            Files.deleteIfExists(target);
            throw failed;
        }
        return true;
    }

    static String jobsJson() {
        LocalDate today = LocalDate.now(JOB_ZONE);
        return JOBS.stream().filter(job -> !job.postedOn().isAfter(today)).map(j -> "{" + field("id", j.id()) + "," + field("title", j.title())
            + "," + field("company", j.company()) + "," + field("location", j.location())
            + "," + field("type", j.type()) + "," + field("skills", j.skills())
            + "," + field("description", j.description())
            + "," + field("postedOn", j.postedOn().toString())
            + "," + field("closesOn", j.closesOn().toString())
            + "," + field("applyUrl", j.applyUrl()) + "," + field("source", j.source())
            + ",\"daysAgo\":" + ChronoUnit.DAYS.between(j.postedOn(), today)
            + ",\"withinMonth\":" + !j.postedOn().isBefore(today.minusMonths(1))
            + ",\"open\":" + j.isOpen(today) + "}").collect(Collectors.joining(",", "[", "]"));
    }

    static String field(String key, String value) {
        return "\"" + key + "\":\"" + escape(value) + "\"";
    }
    static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    static void serve(HttpExchange exchange, String file, String contentType) throws IOException {
        send(exchange, 200, contentType, Files.readString(Path.of("web", file)));
    }

    static void send(HttpExchange exchange, int status, String contentType, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
