// Sound generator. Slide a finger on the pad: across for pitch, up and
// down to choose the wave. The keys a s d f g h j k play a scale.
import javax.microedition.midlet.MIDlet;
import javax.microedition.lcdui.*;

public class Synth extends MIDlet {
    public void startApp() {
        Pad pad = new Pad();
        Display.getDisplay(this).setCurrent(pad);
        new Thread(pad).start();
    }
}

class Pad extends Canvas implements Runnable {
    String[] waves = {"sine", "triangle", "square", "saw", "noise"};
    int[] scale = {262, 294, 330, 349, 392, 440, 494, 523};
    int wave = 0;
    int hz = 440;
    int fx = -1, fy = -1;

    public void run() {
        repaint();
        while (true) {
            if (touched()) {
                fx = touchX();
                fy = touchY();
                // Two notes to every 160 points: the ear hears equal steps.
                hz = (int) (55 * Math.pow(2, fx / 128.0));
                wave = Math.min(4, Math.max(0, (fy - 40) / 88));
                repaint();
                tone(hz, 90, waves[wave]);
            } else {
                if (fx >= 0) {
                    fx = -1;
                    repaint();
                }
                Thread.sleep(20);
            }
        }
    }

    protected void keyPressed(int code) {
        int i = "asdfghjk".indexOf(String.valueOf((char) code));
        if (i < 0) {
            wave = (wave + 1) % 5;
        } else {
            hz = scale[i];
            tone(hz, 250, waves[wave]);
        }
        repaint();
    }

    protected void paint(Graphics g) {
        g.setColor(0, 0, 0);
        g.fillRect(0, 0, 640, 480);
        for (int i = 0; i < 5; i++) {
            g.setPaletteColor(i == wave ? 1 : 17);
            g.fillRect(0, 40 + i * 88, 640, 86);
            g.setPaletteColor(15);
            g.drawString(waves[i], 8, 44 + i * 88, Graphics.TOP | Graphics.LEFT);
        }
        g.setPaletteColor(14);
        g.drawString(hz + " Hz  " + waves[wave], 320, 8, Graphics.TOP | Graphics.HCENTER);
        // The shape of the wave.
        int base = 84 + wave * 88;
        int last = base;
        for (int x = 100; x < 640; x += 3) {
            double p = (x * hz / 20000.0) % 1.0;
            double v = Math.sin(p * 2 * Math.PI);
            if (wave == 1) v = 4 * Math.abs(p - 0.5) - 1;
            if (wave == 2) v = p < 0.5 ? 1 : -1;
            if (wave == 3) v = 2 * p - 1;
            if (wave == 4) v = Math.random() * 2 - 1;
            int y = base - (int) (30 * v);
            if (x > 100) g.drawLine(x - 3, last, x, y);
            last = y;
        }
        if (fx >= 0) g.drawArc(fx - 14, fy - 14, 28, 28, 0, 360);
    }
}
