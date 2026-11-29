package dev.mujocraft.collision;

import com.bulletphysics.collision.dispatch.*;
import com.bulletphysics.collision.narrowphase.*;
import com.bulletphysics.collision.shapes.*;
import com.bulletphysics.linearmath.Transform;
import com.bulletphysics.util.ObjectArrayList;
import dev.mujocraft.physics.ColliderGeometry;
import dev.mujocraft.physics.Frames;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import javax.vecmath.Quat4f;
import javax.vecmath.Vector3f;
import java.util.*;

/** Owner-thread convex queries, never a second dynamics world. Each query has a local floating origin. */
public final class CollisionSpace {
    public static final double SKIN = .001;
    public record Contact(int geometry, int body, Vec3d point, Vec3d normal, double fraction) {}
    public record Motion(Vec3d movement, List<Contact> contacts) {}
    private static final class Entry {
        final ColliderGeometry geometry;
        final CollisionObject object = new CollisionObject();
        Transform previous = new Transform(), current = new Transform();
        Vec3d position = Vec3d.ZERO, previousPosition = Vec3d.ZERO;
        Vec3d velocity = Vec3d.ZERO, angular = Vec3d.ZERO;
        Box bounds;
        Entry(ColliderGeometry geometry) {
            this.geometry = geometry;
            object.setCollisionShape(shape(geometry));
            object.setUserPointer(this);
            previous.setIdentity(); current.setIdentity();
        }
    }
    private final Map<Integer, Entry> entries = new LinkedHashMap<>();
    private Vec3d anchor = Vec3d.ZERO;

    public void clear() {
        entries.clear();
    }
    public void geometry(List<ColliderGeometry> geometry, Vec3d anchor) {
        clear();
        this.anchor = anchor;
        for (ColliderGeometry item : geometry) {
            Entry entry = new Entry(item);
            entries.put(item.id(), entry);
        }
    }
    public Map<Integer,Integer> rebuild(List<ColliderGeometry> geometry, Vec3d anchor, double[] poses) {
        Map<String,Entry> old = new HashMap<>();
        for (Entry entry : entries.values()) old.put(entry.geometry.key(),entry);
        geometry(geometry,anchor); poses(poses,true);
        Map<Integer,Integer> remapping = new HashMap<>();
        for (Entry entry : entries.values()) {
            Entry prior = old.get(entry.geometry.key());
            if (prior == null || !sameShape(prior.geometry,entry.geometry)) continue;
            entry.previous.set(prior.current);
            entry.previousPosition = prior.position;
            remapping.put(prior.geometry.id(),entry.geometry.id());
        }
        return remapping;
    }
    private static boolean sameShape(ColliderGeometry a, ColliderGeometry b) {
        return a.type() == b.type() && a.x() == b.x() && a.y() == b.y() && a.z() == b.z()
            && Arrays.equals(a.vertices(),b.vertices());
    }
    public boolean isEmpty() { return entries.isEmpty(); }
    public boolean contains(int geometry) { return entries.containsKey(geometry); }

    public void poses(double[] nativePoses, boolean initial) {
        if (nativePoses.length != entries.size() * 13) throw new IllegalArgumentException("Collider pose count changed without geometry");
        int i = 0;
        for (Entry entry : entries.values()) {
            entry.previous.set(entry.current);
            entry.previousPosition = entry.position;
            double[] p = Frames.toMinecraft(nativePoses[i], nativePoses[i+1], nativePoses[i+2]);
            double[] q = Frames.quaternionToMinecraft(nativePoses[i+3], nativePoses[i+4], nativePoses[i+5], nativePoses[i+6]);
            entry.current.setIdentity();
            entry.position = new Vec3d(p[0],p[1],p[2]).add(anchor);
            entry.current.setRotation(new Quat4f((float) q[1], (float) q[2], (float) q[3], (float) q[0]));
            if (initial) { entry.previous.set(entry.current); entry.previousPosition = entry.position; }
            entry.object.setWorldTransform(entry.current);
            double[] v = Frames.toMinecraft(nativePoses[i+7], nativePoses[i+8], nativePoses[i+9]);
            double[] a = Frames.toMinecraft(nativePoses[i+10], nativePoses[i+11], nativePoses[i+12]);
            entry.velocity = new Vec3d(v[0], v[1], v[2]); entry.angular = new Vec3d(a[0], a[1], a[2]);
            Vector3f min = new Vector3f(), max = new Vector3f();
            entry.object.getCollisionShape().getAabb(entry.current, min, max);
            entry.bounds = new Box(min.x, min.y, min.z, max.x, max.y, max.z).offset(entry.position);
            i += 13;
        }
    }

    public Vec3d pointVelocity(int geometry, Vec3d point) {
        Entry entry = entries.get(geometry);
        if (entry == null) return Vec3d.ZERO;
        return entry.velocity.add(entry.angular.crossProduct(point.subtract(entry.position)));
    }
    public Vec3d carry(int geometry, Vec3d point) {
        Entry entry = entries.get(geometry);
        if (entry == null) return Vec3d.ZERO;
        Vector3f local = floats(point.subtract(entry.previousPosition));
        Transform inverse = new Transform(); inverse.inverse(entry.previous); inverse.transform(local);
        entry.current.transform(local);
        return vector(local).add(entry.position).subtract(point);
    }
    public double yawChange(int geometry) {
        Entry entry = entries.get(geometry);
        if (entry == null) return 0;
        Vector3f look = new Vector3f(0, 0, 1);
        Transform inverse = new Transform(); inverse.inverse(entry.previous); inverse.basis.transform(look);
        entry.current.basis.transform(look);
        return Math.toDegrees(Math.atan2(-look.x, look.z));
    }
    public int body(int geometry) { return entries.get(geometry).geometry.body(); }

    public Motion push(Box box, int ignoreBody) {
        Vec3d result = Vec3d.ZERO;
        List<Contact> contacts = new ArrayList<>();
        ConvexShape character = entityShape(box);
        for (Entry entry : entries.values()) {
            if (entry.geometry.body() == ignoreBody || entry.bounds == null) continue;
            Vec3d translation = entry.position.subtract(entry.previousPosition);
            if (translation.lengthSquared() < 1e-12) continue;
            Vector3f min = new Vector3f(), max = new Vector3f();
            entry.object.getCollisionShape().getAabb(entry.previous, min, max);
            Box previous = new Box(min.x,min.y,min.z,max.x,max.y,max.z).offset(entry.previousPosition);
            if (!previous.union(entry.bounds).expand(SKIN).intersects(box.offset(result))) continue;
            Vec3d origin = box.getCenter().add(result);
            Transform stationary = at(Vec3d.ZERO);
            var cast = new GjkConvexCast(character, (ConvexShape) entry.object.getCollisionShape(), new VoronoiSimplexSolver());
            var hit = new ConvexCast.CastResult(); hit.fraction = 1; hit.allowedPenetration = 0;
            if (!cast.calcTimeOfImpact(stationary,stationary,at(entry,origin,true),at(entry,origin,false),hit)
                || hit.normal.lengthSquared() < .5 || !Float.isFinite(hit.fraction)) continue;
            Vec3d normal = vector(hit.normal).normalize();
            Vec3d remainder = translation.multiply(1-hit.fraction);
            double advance = remainder.dotProduct(normal);
            if (advance <= 0) continue;
            result = result.add(normal.multiply(advance));
            contacts.add(new Contact(entry.geometry.id(),entry.geometry.body(),
                vector(hit.hitPoint).add(origin).add(remainder),normal,hit.fraction));
        }
        Motion overlap = move(box.offset(result),Vec3d.ZERO,ignoreBody);
        contacts.addAll(overlap.contacts());
        return new Motion(result.add(overlap.movement()),List.copyOf(contacts));
    }

    public Motion move(Box box, Vec3d requested, int ignoreBody) {
        Vec3d result = Vec3d.ZERO;
        List<Contact> contacts = new ArrayList<>();
        // GJK/EPA resolves existing overlaps, including moving/rotating surfaces.
        for (int iteration = 0; iteration < 6; iteration++) {
            Contact deepest = penetration(box.offset(result), ignoreBody);
            if (deepest == null) break;
            Vec3d correction = deepest.normal.multiply(-deepest.fraction + SKIN);
            result = result.add(correction); contacts.add(deepest);
        }
        Vec3d remaining = requested;
        for (int iteration = 0; iteration < 6 && remaining.lengthSquared() > 1e-14; iteration++) {
            Contact hit = sweep(box.offset(result), remaining, ignoreBody);
            if (hit == null) { result = result.add(remaining); break; }
            double fraction = Math.max(0, Math.min(1, hit.fraction));
            result = result.add(remaining.multiply(fraction));
            remaining = remaining.multiply(1 - fraction);
            double inward = remaining.dotProduct(hit.normal);
            if (inward < 0) remaining = remaining.subtract(hit.normal.multiply(inward));
            contacts.add(hit);
            if (fraction == 0 && inward >= -1e-10) break;
        }
        return new Motion(result, List.copyOf(contacts));
    }

    public Contact support(Box box) {
        Contact contact = sweep(box, new Vec3d(0, -.08, 0), -1);
        return contact != null && contact.normal.y > .65 ? contact : null;
    }
    private Contact penetration(Box box, int ignoreBody) {
        ConvexShape entity = entityShape(box);
        Vec3d origin = box.getCenter();
        Transform transform = at(Vec3d.ZERO);
        Contact deepest = null;
        for (Entry entry : entries.values()) {
            if (entry.geometry.body() == ignoreBody || entry.bounds == null || !entry.bounds.intersects(box)) continue;
            var detector = new GjkPairDetector();
            detector.init(entity, (ConvexShape) entry.object.getCollisionShape(), new VoronoiSimplexSolver(), new GjkEpaPenetrationDepthSolver());
            var input = new DiscreteCollisionDetectorInterface.ClosestPointInput();
            input.transformA.set(transform); input.transformB.set(at(entry,origin,false));
            var collector = new PointCollector();
            detector.getClosestPoints(input, collector, null);
            if (!collector.hasResult || collector.distance >= -SKIN || !Float.isFinite(collector.distance)) continue;
            if (collector.normalOnBInWorld.lengthSquared() < .5) continue;
            Vec3d normal = vector(collector.normalOnBInWorld).normalize();
            if (deepest == null || collector.distance < deepest.fraction)
                deepest = new Contact(entry.geometry.id(), entry.geometry.body(),
                    vector(collector.pointInWorld).add(origin), normal, collector.distance);
        }
        return deepest;
    }
    public Contact sweep(Box box, Vec3d movement, int ignoreBody) {
        if (isEmpty() || movement.lengthSquared() < 1e-16) return null;
        Vec3d origin = box.getCenter();
        Transform from = at(Vec3d.ZERO), to = at(movement);
        var callback = new CollisionWorld.ClosestConvexResultCallback(from.origin, to.origin) {
            @Override public float addSingleResult(CollisionWorld.LocalConvexResult hit, boolean worldNormal) {
                Vector3f normal = new Vector3f(hit.hitNormalLocal);
                if (!worldNormal) hit.hitCollisionObject.getWorldTransform(new Transform()).basis.transform(normal);
                if (movement.dotProduct(vector(normal)) >= -1e-9) return closestHitFraction;
                return super.addSingleResult(hit, worldNormal);
            }
        };
        ConvexShape character = entityShape(box);
        Box swept = box.stretch(movement).expand(SKIN);
        for (Entry entry : entries.values()) {
            if (entry.geometry.body() == ignoreBody || entry.bounds == null || !entry.bounds.intersects(swept)) continue;
            CollisionWorld.objectQuerySingle(character, from, to, entry.object, entry.object.getCollisionShape(),
                at(entry,origin,false), callback, 0);
        }
        if (!callback.hasHit() || !Float.isFinite(callback.closestHitFraction) || callback.hitNormalWorld.lengthSquared() < .5) return null;
        Entry entry = (Entry) callback.hitCollisionObject.getUserPointer();
        return new Contact(entry.geometry.id(), entry.geometry.body(), vector(callback.hitPointWorld).add(origin),
            vector(callback.hitNormalWorld).normalize(), callback.closestHitFraction);
    }
    private static ConvexShape entityShape(Box box) {
        BoxShape shape = new BoxShape(new Vector3f((float) Math.max(.001, box.getLengthX()/2-SKIN),
            (float) Math.max(.001, box.getLengthY()/2-SKIN), (float) Math.max(.001, box.getLengthZ()/2-SKIN)));
        shape.setMargin((float) SKIN);
        return shape;
    }
    private static Transform at(Vec3d relative) { Transform t = new Transform(); t.setIdentity(); t.origin.set(floats(relative)); return t; }
    private static Transform at(Entry entry, Vec3d origin, boolean previous) {
        Transform transform = new Transform(previous ? entry.previous : entry.current);
        transform.origin.set(floats((previous ? entry.previousPosition : entry.position).subtract(origin)));
        return transform;
    }
    private static Vector3f floats(Vec3d value) { return new Vector3f((float)value.x,(float)value.y,(float)value.z); }
    private static Vec3d vector(Vector3f value) { return new Vec3d(value.x, value.y, value.z); }

    private static ConvexShape shape(ColliderGeometry geometry) {
        float x = (float) geometry.x(), y = (float) geometry.y(), z = (float) geometry.z();
        ConvexShape shape = switch (geometry.type()) {
            case 2 -> new SphereShape(x);
            case 3 -> new CapsuleShape(x, 2*y);
            case 5 -> new CylinderShape(new Vector3f(x, y, x));
            case 6 -> new BoxShape(new Vector3f(x, z, y));
            case 7 -> {
                var points = new ObjectArrayList<Vector3f>();
                float[] vertices = geometry.vertices();
                for (int i = 0; i < vertices.length; i += 3) points.add(new Vector3f(vertices[i], vertices[i+2], -vertices[i+1]));
                yield new ConvexHullShape(points);
            }
            case 4 -> {
                // Native ellipsoids have no exact JBullet primitive; sample their convex surface.
                var points = new ObjectArrayList<Vector3f>();
                for (int latitude = 0; latitude <= 16; latitude++) for (int longitude = 0; longitude < 32; longitude++) {
                    double phi = Math.PI*latitude/16, theta = 2*Math.PI*longitude/32;
                    points.add(new Vector3f((float) (x*Math.sin(phi)*Math.cos(theta)),
                        (float) (z*Math.cos(phi)), (float) (y*Math.sin(phi)*Math.sin(theta))));
                }
                yield new ConvexHullShape(points);
            }
            default -> throw new IllegalArgumentException("Unsupported collider type " + geometry.type());
        };
        if (!(shape instanceof SphereShape) && !(shape instanceof CapsuleShape)) shape.setMargin((float) SKIN);
        return shape;
    }
}
