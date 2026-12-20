
import javax.swing.*;
import java.awt.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.LinkedList;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class PacketLossClicker extends JFrame {

    // Game State
    private final AtomicInteger packetLossCurrency = new AtomicInteger(0);
    private int timeoutMs = 3000;
    private int timeoutUpgradeCost = 5;
    private double maxPingsPerSecond = 2.0;
    private int rateUpgradeCost = 8;
    private String targetHost = "8.8.8.8";

    // Tired Workers State
    private int tiredWorkers = 0;
    private int workerHireCost = 10;
    private final double workerBaseCps = 0.25; // 1 click every 4 seconds per worker
    private double workerSpeedMultiplier = 1.0;
    private int workerSpeedCost = 15;
    private double accumulatedWorkerClicks = 0.0;

    // Rate Limiter & CPS Tracking
    private final Queue<Long> recentClicks = new LinkedList<>();
    private double tokens = 2.0;
    private long lastTokenRefill = System.currentTimeMillis();

    // Dynamic Anti-Cheat State (1 reply required per 30s worth of pings)
    private final AtomicInteger consecutiveDrops = new AtomicInteger(0);
    private final AtomicBoolean antiCheatLocked = new AtomicBoolean(false);

    // UI Components
    private final JLabel currencyLabel = new JLabel("Packet Loss: 0");
    private final JLabel statusLabel = new JLabel("Status: Ready to farm bad Wi-Fi");
    private final JLabel antiCheatLabel = new JLabel("Anti-Cheat Buffer: 0 / 30 drops");
    private final JButton pingButton = new JButton("SEND PING (8.8.8.8)");
    private final JButton upgradeTimeoutBtn = new JButton();
    private final JButton upgradeRateBtn = new JButton();
    private final JButton hireWorkerBtn = new JButton();
    private final JButton upgradeWorkerSpeedBtn = new JButton();
    private final JTextArea logArea = new JTextArea(10, 44);

    // Thread pool so UI never freezes during slow timeouts or DNS checks
    private final ExecutorService pingPool = Executors.newCachedThreadPool();

    public PacketLossClicker() {
        setTitle("Packet Loss Clicker - Faraday Cage Edition");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLayout(new BorderLayout(10, 10));

        // Top Panel: Stats
        JPanel statsPanel = new JPanel(new GridLayout(4, 1, 5, 5));
        statsPanel.setBorder(BorderFactory.createEmptyBorder(10, 10, 0, 10));
        currencyLabel.setFont(new Font("Monospaced", Font.BOLD, 18));
        statsPanel.add(currencyLabel);
        statsPanel.add(statusLabel);
        statsPanel.add(antiCheatLabel);

        // Target Website / IP Bar
        JPanel targetPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        JTextField hostField = new JTextField(targetHost, 16);
        JButton setHostBtn = new JButton("Set Target");
        setHostBtn.addActionListener(e -> {
            String cleaned = sanitizeHostInput(hostField.getText());
            if (cleaned.isEmpty()) {
                statusLabel.setText("Status: Invalid website or IP!");
                return;
            }
            targetHost = cleaned;
            hostField.setText(targetHost);
            pingButton.setText("SEND PING (" + targetHost + ")");
            log("Target changed to: " + targetHost + " (verifying live DNS on ping...)");
        });
        targetPanel.add(new JLabel("Target Website/IP: "));
        targetPanel.add(hostField);
        targetPanel.add(setHostBtn);
        statsPanel.add(targetPanel);

        // Center Panel: Big Ping Button & Log
        JPanel centerPanel = new JPanel(new BorderLayout(5, 5));
        centerPanel.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 10));
        pingButton.setFont(new Font("SansSerif", Font.BOLD, 16));
        pingButton.setPreferredSize(new Dimension(340, 60));
        pingButton.addActionListener(e -> handlePingClick(false));

        logArea.setEditable(false);
        logArea.setFont(new Font("Monospaced", Font.PLAIN, 12));
        centerPanel.add(pingButton, BorderLayout.NORTH);
        centerPanel.add(new JScrollPane(logArea), BorderLayout.CENTER);

        // Bottom Panel: Upgrades & Workers
        JPanel upgradePanel = new JPanel(new GridLayout(5, 1, 5, 5));
        upgradePanel.setBorder(BorderFactory.createEmptyBorder(0, 10, 10, 10));

        upgradeTimeoutBtn.addActionListener(e -> buyTimeoutUpgrade());
        upgradeRateBtn.addActionListener(e -> buyRateUpgrade());
        hireWorkerBtn.addActionListener(e -> buyTiredWorker());
        upgradeWorkerSpeedBtn.addActionListener(e -> buyWorkerSpeedUpgrade());

        JButton easyModeBtn = new JButton("Switch to Easy Mode (500ms Start Timeout)");
        easyModeBtn.addActionListener(e -> {
            timeoutMs = 500;
            easyModeBtn.setEnabled(false);
            updateUI();
            log("Easy Mode enabled! Timeout dropped to 500ms.");
        });

        upgradePanel.add(upgradeTimeoutBtn);
        upgradePanel.add(upgradeRateBtn);
        upgradePanel.add(hireWorkerBtn);
        upgradePanel.add(upgradeWorkerSpeedBtn);
        upgradePanel.add(easyModeBtn);

        add(statsPanel, BorderLayout.NORTH);
        add(centerPanel, BorderLayout.CENTER);
        add(upgradePanel, BorderLayout.SOUTH);

        updateUI();
        pack();
        setLocationRelativeTo(null);

        // Background timer (100ms tick) for Tired Workers and Anti-Cheat UI
        new Timer(100, e -> {
            processTiredWorkers(0.1);
            updateAntiCheatDisplay();
        }).start();
    }

    // Strips http://, https://, paths, and ports so users can paste full website URLs
    private String sanitizeHostInput(String raw) {
        if (raw == null) return "";
        String input = raw.trim();
        if (input.isEmpty()) return "";

        try {
            if (input.contains("://")) {
                URI uri = new URI(input);
                if (uri.getHost() != null) {
                    return uri.getHost().trim();
                }
            }
        } catch (Exception ignored) {
        }

        input = input.replaceFirst("^(?i)(https?://)", "");
        int slashIdx = input.indexOf('/');
        if (slashIdx != -1) {
            input = input.substring(0, slashIdx);
        }
        int colonIdx = input.indexOf(':');
        if (colonIdx != -1) {
            input = input.substring(0, colonIdx);
        }
        return input.trim();
    }

    // Checks if the target resolves to a real, routable public IP (anti-fake/non-live server)
    private String validateLiveServer(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses == null || addresses.length == 0) {
                return "DNS returned no records";
            }

            for (InetAddress addr : addresses) {
                if (addr.isAnyLocalAddress() || addr.isLoopbackAddress()
                        || addr.isLinkLocalAddress() || addr.isMulticastAddress()) {
                    return "Local/Loopback/Multicast IP blocked (" + addr.getHostAddress() + ")";
                }

                byte[] b = addr.getAddress();
                if (b.length == 4) {
                    int b0 = b[0] & 0xFF;
                    int b1 = b[1] & 0xFF;
                    int b2 = b[2] & 0xFF;

                    // Block 0.0.0.0/8, 127.0.0.0/8, and RFC 5737 TEST-NET / benchmarking ranges
                    if (b0 == 0 || b0 == 127
                            || (b0 == 192 && b1 == 0 && b2 == 2)       // TEST-NET-1
                            || (b0 == 198 && b1 == 51 && b2 == 100)    // TEST-NET-2
                            || (b0 == 203 && b1 == 0 && b2 == 113)     // TEST-NET-3
                            || (b0 == 198 && (b1 == 18 || b1 == 19))   // Benchmark range
                            || b0 >= 224) {                            // Multicast / Reserved
                        return "Non-live/Reserved IP blocked (" + addr.getHostAddress() + ")";
                    }
                }
            }
            return null; // Valid live server DNS!
        } catch (UnknownHostException e) {
            return "NXDOMAIN / Fake domain (DNS resolution failed)";
        } catch (Exception e) {
            return "DNS check error (" + e.getMessage() + ")";
        }
    }

    private void processTiredWorkers(double deltaSeconds) {
        if (tiredWorkers <= 0) {
            return;
        }
        double totalWorkerCps = tiredWorkers * workerBaseCps * workerSpeedMultiplier;
        accumulatedWorkerClicks += totalWorkerCps * deltaSeconds;

        while (accumulatedWorkerClicks >= 1.0) {
            accumulatedWorkerClicks -= 1.0;
            handlePingClick(true);
        }
    }

    private void handlePingClick(boolean isWorker) {
        long now = System.currentTimeMillis();

        // 1. Token Bucket Rate Limiter
        double elapsedSeconds = (now - lastTokenRefill) / 1000.0;
        tokens = Math.min(maxPingsPerSecond, tokens + elapsedSeconds * maxPingsPerSecond);
        lastTokenRefill = now;

        if (tokens < 1.0) {
            if (!isWorker) {
                statusLabel.setText("Status: RATE LIMITED! Upgrade ISP Cap!");
            }
            return;
        }
        tokens -= 1.0;

        // 2. Track Click Rate (CPS) for Dynamic Anti-Cheat
        synchronized (recentClicks) {
            recentClicks.add(now);
            while (!recentClicks.isEmpty() && now - recentClicks.peek() > 5000) {
                recentClicks.poll();
            }
        }

        // 3. Verify live server DNS & fire real OS ping asynchronously

final int currentTimeout = timeoutMs;
final String currentTarget = targetHost;
pingPool.submit(() -> executeRealPing(currentTarget, currentTimeout));
}
private void executeRealPing(String host, int timeout) {
// Non-live / Fake server DNS detection
String dnsFailureReason = validateLiveServer(host);
if (dnsFailureReason != null) {
SwingUtilities.invokeLater(() -> {
statusLabel.setText("Status: FAKE/DEAD TARGET BLOCKED! (" + host + ")");
log("ANTI-CHEAT: Blocked [" + host + "] -> " + dnsFailureReason);
});
return;
}
boolean isWindows = System.getProperty("os.name").toLowerCase().contains("win");
ProcessBuilder pb = isWindows
? new ProcessBuilder("ping", "-n", "1", "-w", String.valueOf(timeout), host)
: new ProcessBuilder("ping", "-c", "1", "-W", String.valueOf(Math.max(1, timeout / 1000)), host);
try {
long start = System.currentTimeMillis();
Process process = pb.start();
BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
String line;
boolean gotReply = false;
boolean hostUnreachable = false;
while ((line = reader.readLine()) != null) {
String lower = line.toLowerCase();
if (lower.contains("ttl=")) {
gotReply = true;
}
if (lower.contains("could not find host") || lower.contains("unknown host")
|| lower.contains("name or service not known")) {
hostUnreachable = true;
}
}
process.waitFor();
long rtt = System.currentTimeMillis() - start;
if (hostUnreachable) {
SwingUtilities.invokeLater(() -> {
statusLabel.setText("Status: FAKE/DEAD TARGET BLOCKED!");
log("ANTI-CHEAT: OS ping could not resolve host [" + host + "]");
});
return;
}
if (gotReply) {
// Successful ping resets anti-cheat streak!
consecutiveDrops.set(0);
if (antiCheatLocked.getAndSet(false)) {
SwingUtilities.invokeLater(() -> log("ANTI-CHEAT CLEARED! Connection alive."));
}
SwingUtilities.invokeLater(() -> {
statusLabel.setText("Status: Reply from " + host + " (" + rtt + "ms) - NO LOOT");
log("Reply from " + host + " (" + rtt + "ms) -> Anti-cheat reset.");
updateAntiCheatDisplay();
});
} else {
// Packet Loss! Check Anti-Cheat before awarding
int drops = consecutiveDrops.incrementAndGet();
int allowedLimit = getDynamicDropLimit();
if (drops > allowedLimit) {
antiCheatLocked.set(true);
SwingUtilities.invokeLater(() -> {
statusLabel.setText("Status: ANTI-CHEAT LOCKED! Need 1 reply!");
log("DROP #" + drops + " -> BLOCKED BY ANTI-CHEAT (Disconnected?)");
updateAntiCheatDisplay();
});
} else {
int total = packetLossCurrency.incrementAndGet();
SwingUtilities.invokeLater(() -> {
currencyLabel.setText("Packet Loss: " + total);
statusLabel.setText("Status: REQUEST TIMED OUT (+1 Packet Loss!)");
log("TIMEOUT [" + host + "] (" + timeout + "ms) -> +1 Packet Loss! (Streak: " + drops + "/" + allowedLimit + ")");
updateUI();
});
}
}
} catch (Exception ex) {
SwingUtilities.invokeLater(() -> log("Ping error: " + ex.getMessage()));
}
}
// Scales allowed consecutive drops based on active CPS (30 seconds worth of clicks)
private int getDynamicDropLimit() {
long now = System.currentTimeMillis();
double cps;
synchronized (recentClicks) {
while (!recentClicks.isEmpty() && now - recentClicks.peek() > 5000) {
recentClicks.poll();
}
cps = Math.max(1.0, recentClicks.size() / 5.0);
}
return (int) Math.ceil(cps * 30.0);
}
private void buyTimeoutUpgrade() {
if (packetLossCurrency.get() >= timeoutUpgradeCost && timeoutMs > 100) {
packetLossCurrency.addAndGet(-timeoutUpgradeCost);
timeoutMs = Math.max(100, (int) (timeoutMs * 0.90));
timeoutUpgradeCost = (int) Math.ceil(timeoutUpgradeCost * 1.6);
log("Upgraded Timeout! New threshold: " + timeoutMs + "ms");
updateUI();
}
}
private void buyRateUpgrade() {
if (packetLossCurrency.get() >= rateUpgradeCost) {
packetLossCurrency.addAndGet(-rateUpgradeCost);
maxPingsPerSecond += 0.5;
rateUpgradeCost = (int) Math.ceil(rateUpgradeCost * 1.7);
log("Bribed ISP! New rate limit: " + String.format("%.1f", maxPingsPerSecond) + " pings/sec");
updateUI();
}
}
private void buyTiredWorker() {
if (packetLossCurrency.get() >= workerHireCost) {
packetLossCurrency.addAndGet(-workerHireCost);
tiredWorkers++;
workerHireCost = (int) Math.ceil(workerHireCost * 1.5);
log("Hired Tired Worker #" + tiredWorkers + " (yawning loudly...)");
updateUI();
}
}
private void buyWorkerSpeedUpgrade() {
if (packetLossCurrency.get() >= workerSpeedCost && tiredWorkers > 0) {
packetLossCurrency.addAndGet(-workerSpeedCost);
workerSpeedMultiplier *= 1.15;
workerSpeedCost = (int) Math.ceil(workerSpeedCost * 1.65);
log("Upgraded Worker Speed! Multiplier: " + String.format("%.2fx", workerSpeedMultiplier));
updateUI();
}
}
private void updateUI() {
int currentPoints = packetLossCurrency.get();
currencyLabel.setText("Packet Loss: " + currentPoints);
int nextTimeout = Math.max(100, (int) (timeoutMs * 0.90));
upgradeTimeoutBtn.setText("Faster Timeout (" + timeoutMs + "ms -> " + nextTimeout + "ms) | Cost: " + timeoutUpgradeCost);
upgradeRateBtn.setText("Bribe ISP Rate Limit (" + String.format("%.1f", maxPingsPerSecond) + "/s -> " + String.format("%.1f", maxPingsPerSecond + 0.5) + "/s) | Cost: " + rateUpgradeCost);
double currentWorkerCps = tiredWorkers * workerBaseCps * workerSpeedMultiplier;
hireWorkerBtn.setText("Add Tired Worker (Owned: " + tiredWorkers + " | Total: " + String.format("%.2f", currentWorkerCps) + "/s) | Cost: " + workerHireCost);
upgradeWorkerSpeedBtn.setText("Upgrade Worker Speed (" + String.format("%.2fx", workerSpeedMultiplier) + " -> " + String.format("%.2fx", workerSpeedMultiplier * 1.15) + ") | Cost: " + workerSpeedCost);
upgradeTimeoutBtn.setEnabled(currentPoints >= timeoutUpgradeCost && timeoutMs > 100);
upgradeRateBtn.setEnabled(currentPoints >= rateUpgradeCost);
hireWorkerBtn.setEnabled(currentPoints >= workerHireCost);
upgradeWorkerSpeedBtn.setEnabled(currentPoints >= workerSpeedCost && tiredWorkers > 0);
updateAntiCheatDisplay();
}
private void updateAntiCheatDisplay() {
int limit = getDynamicDropLimit();
int drops = consecutiveDrops.get();
antiCheatLabel.setText("Anti-Cheat Buffer (30s x CPS): " + drops + " / " + limit + " consecutive drops");
antiCheatLabel.setForeground(drops > limit ? Color.RED : (drops > limit * 0.7 ? Color.ORANGE.darker() : Color.BLACK));
}
private void log(String msg) {
logArea.append(msg + "\n");
logArea.setCaretPosition(logArea.getDocument().getLength());
}
public static void main(String[] args) {
SwingUtilities.invokeLater(() -> new PacketLossClicker().setVisible(true));
}
}

