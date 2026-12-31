import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.util.concurrent.TimeoutException;

/**
 * Reads the screen for emulator_check.py, as "uiautomator dump --compressed" does, but stays running. Starting that
 * command takes longer than reading, and it always waits a second first. It answers each line it is sent with one line:
 * the screen as XML, or why it couldn't be read.
 */
public class ScreenReader {
    private static final long QUIET = 400, PATIENCE = 5000;

    public static void main(String[] args) throws Exception {
        // Android's own class for the command connects without an app, and an ordinary program can't name it
        Class<?> type = Class.forName("com.android.uiautomator.core.UiAutomationShellWrapper");
        Object wrapper = type.getDeclaredConstructor().newInstance();
        type.getMethod("connect").invoke(wrapper);
        UiAutomation phone = (UiAutomation) type.getMethod("getUiAutomation").invoke(wrapper);
        PrintStream out = new PrintStream(System.out, false, "UTF-8");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        out.println("ready");
        out.flush();
        while (in.readLine() != null) {
            out.println(read(phone));
            out.flush();
        }
        System.exit(0);
    }

    private static String read(UiAutomation phone) {
        try {
            phone.waitForIdle(QUIET, PATIENCE);
        } catch (TimeoutException e) {
            return "something kept moving";
        }
        // Setting this also forgets what was read before, so nothing old is given again
        AccessibilityServiceInfo info = phone.getServiceInfo();
        info.flags &= ~AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        phone.setServiceInfo(info);
        AccessibilityNodeInfo root = phone.getRootInActiveWindow();
        if (root == null) return "no window is open";
        Rect screen = new Rect();
        root.getBoundsInScreen(screen);
        StringBuilder xml = new StringBuilder("<?xml version='1.0' encoding='UTF-8'?><hierarchy>");
        write(root, screen, xml);
        return xml.append("</hierarchy>").toString();
    }

    private static void write(AccessibilityNodeInfo node, Rect screen, StringBuilder xml) {
        Rect place = new Rect();
        node.getBoundsInScreen(place);
        if (!place.intersect(screen)) place.setEmpty();
        xml.append("<node");
        attribute(xml, "text", node.getText());
        attribute(xml, "content-desc", node.getContentDescription());
        attribute(xml, "class", node.getClassName());
        attribute(xml, "package", node.getPackageName());
        attribute(xml, "bounds", "[" + place.left + "," + place.top + "][" + place.right + "," + place.bottom + "]");
        xml.append(">");
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && child.isVisibleToUser()) write(child, screen, xml);
        }
        xml.append("</node>");
    }

    private static void attribute(StringBuilder xml, String name, CharSequence value) {
        xml.append(' ').append(name).append("=\"");
        for (int i = 0; value != null && i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '&' || c == '<' || c == '"' || c == '\n' || c == '\t') xml.append("&#").append((int) c).append(';');
            else if (c < ' ' || c == 0xFFFE || c == 0xFFFF) xml.append('.');
            else xml.append(c);
        }
        xml.append('"');
    }
}
