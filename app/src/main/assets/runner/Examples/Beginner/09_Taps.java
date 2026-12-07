// Micro Java: a MIDlet with a Canvas. Touch the screen to leave dots,
// press a key to change the colour.
import javax.microedition.midlet.MIDlet;
import javax.microedition.lcdui.*;

public class Taps extends MIDlet {
    public void startApp() {
        Display.getDisplay(this).setCurrent(new Board());
    }
    public void pauseApp() {}
    public void destroyApp(boolean unconditional) {}
}

class Board extends Canvas {
    private int colour = 14;
    private int x = -1, y = -1;
    private int count = 0;

    protected void paint(Graphics g) {
        if (x >= 0) {
            g.setPaletteColor(colour);
            g.fillArc(x - 12, y - 12, 24, 24, 0, 360);
        }
        g.setColor(0, 0, 0);
        g.fillRect(0, 0, getWidth(), 20);
        g.setColor(255, 255, 255);
        g.drawString("TOUCH ME   DOTS: " + count, getWidth() / 2, 2, Graphics.TOP | Graphics.HCENTER);
    }

    protected void pointerPressed(int px, int py) { dot(px, py); }
    protected void pointerDragged(int px, int py) { dot(px, py); }
    protected void keyPressed(int code) { colour = 1 + (colour % 15); }

    private void dot(int px, int py) {
        x = px;
        y = py;
        count++;
        repaint();
    }
}
