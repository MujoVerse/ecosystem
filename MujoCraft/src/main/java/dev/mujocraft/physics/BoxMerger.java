package dev.mujocraft.physics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Merge only face-adjacent boxes with identical spans on both other axes. */
public final class BoxMerger {
    private static final Comparator<CollisionBox>[] ORDERS = orders();
    private BoxMerger() {}

    @SuppressWarnings("unchecked")
    private static Comparator<CollisionBox>[] orders() {
        Comparator<CollisionBox>[] result = new Comparator[3];
        for (int axis = 0; axis < 3; axis++) {
            int selected = axis;
            result[axis] = (left, right) -> compare(left, right, selected);
        }
        return result;
    }

    // The same five keys as the chained comparator, without recursive delegates.
    private static int compare(CollisionBox left, CollisionBox right, int axis) {
        int a = (axis + 1) % 3, b = (axis + 2) % 3;
        int order = Double.compare(left.min(a), right.min(a));
        if (order == 0) order = Double.compare(left.max(a), right.max(a));
        if (order == 0) order = Double.compare(left.min(b), right.min(b));
        if (order == 0) order = Double.compare(left.max(b), right.max(b));
        if (order == 0) order = Double.compare(left.min(axis), right.min(axis));
        return order;
    }

    public static List<CollisionBox> merge(List<CollisionBox> input) {
        List<CollisionBox> boxes = new ArrayList<>(input);
        int previous;
        do {
            previous = boxes.size();
            boxes = pass(boxes, 0);
            boxes = pass(boxes, 2);
            boxes = pass(boxes, 1);
        } while (boxes.size() < previous);
        return List.copyOf(boxes);
    }

    private static List<CollisionBox> pass(List<CollisionBox> input, int axis) {
        int a = (axis + 1) % 3, b = (axis + 2) % 3;
        input.sort(ORDERS[axis]);
        List<CollisionBox> output = new ArrayList<>(input.size());
        for (CollisionBox next : input) {
            if (!output.isEmpty()) {
                CollisionBox last = output.getLast();
                if (last.min(a) == next.min(a) && last.max(a) == next.max(a)
                    && last.min(b) == next.min(b) && last.max(b) == next.max(b)
                    && last.max(axis) == next.min(axis)) {
                    output.set(output.size() - 1, last.extend(axis, next.max(axis)));
                    continue;
                }
            }
            output.add(next);
        }
        return output;
    }
}
