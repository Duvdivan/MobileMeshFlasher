import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.util.List;

/**
 * Reads the emulator's screen and taps it, in milliseconds, for phone.py. `uiautomator dump` and
 * `input tap` start a new process each time and take a second or two; this stays running. It uses the same
 * UiAutomation service they do.
 *
 * Commands, one per line: "dump", "tap x y", "swipe x1 y1 x2 y2 ms", "text <words>", "quit".
 */
public class UiServer {
    static UiAutomation ui;

    public static void main(String[] args) {
        Looper.prepareMainLooper();                  // the accessibility client posts to the main thread
        new Thread(() -> { try { serve(); } catch (Throwable t) { t.printStackTrace(); System.exit(1); } }).start();
        Looper.loop();
    }

    static void serve() throws Exception {
        HandlerThread thread = new HandlerThread("ui");
        thread.start();
        Class<?> connection = Class.forName("android.app.UiAutomationConnection");
        ui = (UiAutomation) UiAutomation.class
            .getConstructor(Looper.class, Class.forName("android.app.IUiAutomationConnection"))
            .newInstance(thread.getLooper(), connection.getConstructor().newInstance());
        UiAutomation.class.getMethod("connect").invoke(ui);
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(info);
        LocalServerSocket server = new LocalServerSocket("boardsim-ui");
        System.out.println("listening");
        while (true) {
            LocalSocket s = server.accept();
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
            PrintStream out = new PrintStream(s.getOutputStream(), false, "UTF-8");
            String line;
            while ((line = in.readLine()) != null) {
                String[] w = line.split(" ", 2);
                try {
                    if (w[0].equals("dump")) dump(out);
                    else if (w[0].equals("quit")) { ui.getClass().getMethod("disconnect").invoke(ui); System.exit(0); }
                    else {
                        String[] n = w[1].split(" ");
                        if (w[0].equals("tap")) swipe(num(n[0]), num(n[1]), num(n[0]), num(n[1]), 40);
                        else if (w[0].equals("swipe")) swipe(num(n[0]), num(n[1]), num(n[2]), num(n[3]), (int) num(n[4]));
                    }
                } catch (Throwable t) { out.println("error " + t); }
                out.println("."); out.flush();
            }
            s.close();
        }
    }

    static float num(String s) { return Float.parseFloat(s); }

    static void swipe(float x1, float y1, float x2, float y2, int ms) {
        long down = SystemClock.uptimeMillis();
        send(down, down, MotionEvent.ACTION_DOWN, x1, y1);
        int steps = Math.max(1, ms / 16);
        for (int i = 1; i <= steps; i++) {
            SystemClock.sleep(Math.max(1, ms / steps));
            float f = (float) i / steps;
            send(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * f, y1 + (y2 - y1) * f);
        }
        send(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x2, y2);
    }

    static void send(long down, long at, int action, float x, float y) {
        // said to be a finger, because some lists (Android's file chooser) ignore a touch that is nothing in particular
        MotionEvent.PointerProperties who = new MotionEvent.PointerProperties();
        who.id = 0; who.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords where = new MotionEvent.PointerCoords();
        where.x = x; where.y = y; where.pressure = 1; where.size = 1;
        ui.injectInputEvent(MotionEvent.obtain(down, at, action, 1, new MotionEvent.PointerProperties[] {who}, new MotionEvent.PointerCoords[] {where},
            0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0), true);
    }

    static void dump(PrintStream out) {
        ui.clearCache();                              // or it repeats what it saw before the last change
        List<AccessibilityWindowInfo> windows = ui.getWindows();
        for (int i = windows.size() - 1; i >= 0; i--) {
            AccessibilityWindowInfo w = windows.get(i);
            if (w.getType() == AccessibilityWindowInfo.TYPE_SYSTEM || w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
            // Asking for a node's descendants along with it saves a round trip to the app for each one, and a
            // window that closes meanwhile would otherwise cost five seconds for every node still asked for.
            AccessibilityNodeInfo root = w.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_DEPTH_FIRST | AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE);
            if (root != null) walk(out, root, w.getLayer(), SystemClock.uptimeMillis() + 3000);
        }
    }

    static String clean(CharSequence s) { return s == null ? "" : s.toString().replace("\\", "\\\\").replace("\n", "\\n").replace("\t", " "); }

    static void walk(PrintStream out, AccessibilityNodeInfo n, int layer, long deadline) {
        if (!n.isVisibleToUser() || SystemClock.uptimeMillis() > deadline) return;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        String flags = (n.isEnabled() ? "e" : "") + (n.isChecked() ? "c" : "") + (n.isClickable() ? "k" : "") + (n.isScrollable() ? "s" : "")
            + (n.isEditable() ? "t" : "") + (n.isFocused() ? "f" : "") + (n.isSelected() ? "x" : "");
        out.println(layer + "\t" + r.left + "\t" + r.top + "\t" + r.right + "\t" + r.bottom + "\t" + flags + "\t" + clean(n.getClassName()) + "\t"
            + clean(n.getPackageName()) + "\t" + clean(n.getViewIdResourceName()) + "\t" + clean(n.getText()) + "\t" + clean(n.getContentDescription()) + "\t"
            + clean(n.getHintText()) + "\t" + clean(n.getStateDescription()));
        for (int i = 0; i < n.getChildCount(); i++) { AccessibilityNodeInfo c = n.getChild(i); if (c != null) walk(out, c, layer, deadline); }
    }
}
