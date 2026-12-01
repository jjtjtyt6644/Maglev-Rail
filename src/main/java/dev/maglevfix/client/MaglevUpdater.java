package dev.maglevfix.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Locale;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

/**
 * Update checker + one-click installer from GitHub Releases (github.com/jjtjtyt6644/Maglev-Rail), same idea as
 * Magma Client's: download the new jar as .new next to the old one, and a tiny helper swaps them the moment
 * Minecraft closes (Windows locks the running jar).
 */
public final class MaglevUpdater {
    public static final String REPO = "jjtjtyt6644/Maglev-Rail";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final Logger LOG = LogUtils.getLogger();
    private static final HttpClient HTTP = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(10)).build();

    public enum State { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, READY, ERROR }

    private static volatile State state = State.IDLE;
    private static volatile String latest = "", notes = "", message = "", assetUrl, assetName;
    private static volatile float progress;

    private MaglevUpdater() {}

    public static State state() { return state; }
    public static String latest() { return latest; }
    public static String notes() { return notes; }
    public static String message() { return message; }
    public static float progress() { return progress; }

    public static String installed() {
        return ModList.get().getModContainerById("maglevfix").map(c -> c.getModInfo().getVersion().toString()).orElse("?");
    }

    private static Path currentJar() {
        try {
            Path p = ModList.get().getModFileById("maglevfix").getFile().getFilePath();
            return p != null && p.toString().endsWith(".jar") && Files.isRegularFile(p) ? p : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static boolean canInstall() { return FMLEnvironment.production && currentJar() != null; }

    static boolean newer(String a, String b) {
        String[] x = a.split("[.\\-+]"), y = b.split("[.\\-+]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return p > q;
        }
        return false;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D", "")); } catch (NumberFormatException e) { return 0; }
    }

    private static String summarize(String body) {
        StringBuilder sb = new StringBuilder();
        for (String line : body.split("\r?\n")) {
            String t = line.replaceAll("[*_`#>]", "").replaceFirst("^\\s*[-•]\\s*", "").trim();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(t);
            if (sb.length() > 160) break;
        }
        return sb.toString();
    }

    /** Check GitHub in the background (once per game session unless forced). */
    public static void checkAsync(boolean force) {
        if (state == State.CHECKING || state == State.DOWNLOADING || state == State.READY) return;
        if (!force && state != State.IDLE) return;
        state = State.CHECKING;
        message = "Checking for updates...";
        Thread t = new Thread(() -> {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(API)).header("Accept", "application/vnd.github+json")
                        .header("User-Agent", "MaglevRail-Updater").timeout(Duration.ofSeconds(15)).GET().build();
                HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() != 200) throw new IllegalStateException("GitHub answered " + res.statusCode());
                JsonObject o = JsonParser.parseString(res.body()).getAsJsonObject();
                String tag = o.get("tag_name").getAsString().replaceFirst("^[vV]", "");
                String url = null, name = null;
                for (JsonElement e : o.getAsJsonArray("assets")) {
                    JsonObject a = e.getAsJsonObject();
                    String n = a.get("name").getAsString();
                    if (n.toLowerCase(Locale.ROOT).endsWith(".jar") && !n.contains("sources")) { url = a.get("browser_download_url").getAsString(); name = n; }
                }
                latest = tag;
                notes = summarize(o.has("body") && !o.get("body").isJsonNull() ? o.get("body").getAsString() : "");
                if (!newer(tag, installed())) { state = State.UP_TO_DATE; message = "You're up to date"; return; }
                if (url == null || !url.startsWith("https://github.com/")) { state = State.ERROR; message = "Release " + tag + " has no jar"; return; }
                assetUrl = url; assetName = name;
                state = State.AVAILABLE;
                message = "Version " + tag + " is available";
            } catch (Exception e) {
                state = State.ERROR;
                message = "Update check failed (offline?)";
                LOG.warn("[Maglev] Update check failed: {}", e.toString());
            }
        }, "Maglev-Updater");
        t.setDaemon(true);
        t.start();
    }

    /** Download the new jar; it gets swapped in automatically when Minecraft closes. */
    public static void downloadAsync() {
        if (state != State.AVAILABLE || assetUrl == null) return;
        if (!canInstall()) { message = "Test copy - download it from GitHub instead"; return; }
        state = State.DOWNLOADING;
        progress = 0;
        message = "Downloading " + latest + "...";
        Thread t = new Thread(() -> {
            try {
                Path mods = FMLPaths.MODSDIR.get();
                Path part = mods.resolve(assetName + ".part"), fresh = mods.resolve(assetName + ".new");
                HttpRequest req = HttpRequest.newBuilder(URI.create(assetUrl)).header("User-Agent", "MaglevRail-Updater")
                        .timeout(Duration.ofMinutes(2)).GET().build();
                HttpResponse<InputStream> res = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (res.statusCode() != 200) throw new IllegalStateException("download answered " + res.statusCode());
                long total = res.headers().firstValueAsLong("Content-Length").orElse(-1);
                try (InputStream in = res.body(); var out = Files.newOutputStream(part)) {
                    byte[] buf = new byte[16384];
                    long done = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        done += n;
                        if (total > 0) progress = (float) done / total;
                    }
                }
                if (Files.size(part) < 5_000) throw new IllegalStateException("download looks broken");
                Files.move(part, fresh, StandardCopyOption.REPLACE_EXISTING);
                armSwap(fresh);
                progress = 1;
                state = State.READY;
                message = "Update " + latest + " ready - restart Minecraft to finish";
            } catch (Exception e) {
                state = State.ERROR;
                message = "Download failed - try again";
                LOG.warn("[Maglev] Update download failed: {}", e.toString());
            }
        }, "Maglev-Updater-Download");
        t.setDaemon(true);
        t.start();
    }

    private static String q(Object o) { return "'" + o.toString().replace("'", "''") + "'"; }

    /** Helper that waits for this game to close, then removes the old jar and moves the new one into place. */
    private static void armSwap(Path fresh) throws Exception {
        Path old = currentJar();
        if (old == null) return;
        Path target = fresh.resolveSibling(fresh.getFileName().toString().replaceFirst("[.]new$", ""));
        long pid = ProcessHandle.current().pid();
        ProcessBuilder pb;
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            String ps = String.join(System.lineSeparator(),
                    "$ErrorActionPreference = 'SilentlyContinue'",
                    "Wait-Process -Id " + pid,
                    "Start-Sleep -Seconds 1",
                    "Remove-Item -LiteralPath " + q(old) + " -Force",
                    "Move-Item -LiteralPath " + q(fresh) + " -Destination " + q(target) + " -Force",
                    "Remove-Item -LiteralPath $MyInvocation.MyCommand.Path -Force");
            Path script = FMLPaths.GAMEDIR.get().resolve("maglev-update.ps1");
            Files.writeString(script, ps);
            pb = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                    "-WindowStyle", "Hidden", "-File", script.toString());
        } else {
            pb = new ProcessBuilder("sh", "-c", "while kill -0 " + pid + " 2>/dev/null; do sleep 1; done; rm -f '" + old + "'; mv -f '" + fresh + "' '" + target + "'");
        }
        pb.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    /** On startup: a previous download wasn't swapped in yet (e.g. PC shut down) - arm it again. */
    public static void resumePending() {
        if (!canInstall()) return;
        try (var files = Files.list(FMLPaths.MODSDIR.get())) {
            files.filter(p -> p.getFileName().toString().startsWith("maglevrail") && p.getFileName().toString().endsWith(".jar.new"))
                    .findFirst().ifPresent(p -> {
                        try { armSwap(p); state = State.READY; message = "Update ready - restart Minecraft to finish"; } catch (Exception ignored) { }
                    });
        } catch (Exception ignored) {
        }
    }
}
