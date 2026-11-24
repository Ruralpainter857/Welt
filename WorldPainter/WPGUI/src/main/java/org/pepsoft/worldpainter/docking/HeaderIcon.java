package org.pepsoft.worldpainter.docking;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;

/**
 * The small line icons of the dock panel headers, drawn in the foreground colour of the button they are on, so that
 * they suit the light and the dark theme alike and stay sharp at any scale.
 */
final class HeaderIcon implements Icon {
    enum Shape {
        /** A window with an arrow out of it: float the panel. */
        FLOAT,
        /** An open pin: hide the panel automatically. */
        PIN,
        /** A pin pushed in: the panel hides automatically. */
        PINNED
    }

    HeaderIcon(Shape shape) {
        this.shape = shape;
    }

    @Override
    public void paintIcon(Component component, Graphics graphics, int x, int y) {
        final Graphics2D g2 = (Graphics2D) graphics.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            final Color colour = component.isEnabled() ? component.getForeground()
                    : UIManager.getColor("Label.disabledForeground");
            g2.setColor((colour != null) ? colour : Color.GRAY);
            g2.translate(x, y);
            final float scale = SIZE / 16f;
            g2.scale(scale, scale);
            g2.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            switch (shape) {
                case FLOAT -> {
                    g2.draw(new RoundRectangle2D.Float(2.5f, 4.5f, 9f, 9f, 2f, 2f));
                    g2.draw(new Line2D.Float(7.5f, 8.5f, 13.5f, 2.5f));
                    final Path2D head = new Path2D.Float();
                    head.moveTo(9.5f, 2.5f);
                    head.lineTo(13.5f, 2.5f);
                    head.lineTo(13.5f, 6.5f);
                    g2.draw(head);
                }
                case PIN, PINNED -> {
                    final Path2D pin = new Path2D.Float();
                    pin.moveTo(6f, 2.5f);
                    pin.lineTo(10f, 2.5f);
                    pin.lineTo(9.5f, 6.5f);
                    pin.lineTo(11.5f, 9f);
                    pin.lineTo(4.5f, 9f);
                    pin.lineTo(6.5f, 6.5f);
                    pin.closePath();
                    if (shape == Shape.PINNED) {
                        g2.fill(pin);
                    }
                    g2.draw(pin);
                    g2.draw(new Line2D.Float(8f, 9f, 8f, 13.5f));
                    if (shape == Shape.PINNED) {
                        g2.fill(new Ellipse2D.Float(7.2f, 12.7f, 1.6f, 1.6f));
                    }
                }
            }
        } finally {
            g2.dispose();
        }
    }

    @Override
    public int getIconWidth() {
        return SIZE;
    }

    @Override
    public int getIconHeight() {
        return SIZE;
    }

    private final Shape shape;

    /** Follows the user interface scale, as the rest of the interface does. */
    private static final int SIZE = Math.round(14 * Math.max(1f, UIManager.getFont("Label.font").getSize2D() / 12f));
}
