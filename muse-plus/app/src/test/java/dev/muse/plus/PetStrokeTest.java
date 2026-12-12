package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

public class PetStrokeTest {
    @Test public void recognizesShortBackAndForthNearAnchor() {
        var stroke = new PetStroke(12, 52);
        stroke.move(18, 4);
        stroke.move(-15, 5);
        assertTrue(stroke.finishesAt(0, 3, 650));
    }

    @Test public void keepsStraightAndLongDragsAsMoves() {
        var straight = new PetStroke(12, 52);
        straight.move(20, 0);
        assertFalse(straight.finishesAt(37, 0, 450));
        var longDrag = new PetStroke(12, 52);
        longDrag.move(65, 0);
        longDrag.move(-16, 0);
        assertFalse(longDrag.finishesAt(0, 0, 700));
    }
}
