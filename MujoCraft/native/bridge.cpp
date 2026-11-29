#include <jni.h>
#include <mujoco/mujoco.h>
#include <algorithm>
#include <cmath>
#include <csetjmp>
#include <cstdio>
#include <type_traits>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <limits>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
// MuJoCo 3.8.0's own Python binding uses this pattern (python/mujoco/errors.h).
// No C++ exception crosses MuJoCo C frames, JNI, or a frame owning RAII objects.
struct MujocoError : std::runtime_error { using std::runtime_error::runtime_error; };
thread_local std::jmp_buf* error_target = nullptr;
thread_local char error_message[2048];
thread_local char cleanup_message[2048];
struct WarningSink { uint64_t callbacks = 0; uint64_t collision_fallbacks = 0; char first[1024] = {}; };
thread_local WarningSink* warning_sink = nullptr;
[[noreturn]] void on_error(const char* message) {
    std::snprintf(error_message, sizeof(error_message), "%s", message);
    // Every bridge call into MuJoCo is guarded, on the same calling thread.
    std::longjmp(*error_target, 1);
}
void on_warning(const char* message) {
    if (warning_sink) {
        ++warning_sink->callbacks;
        if (!warning_sink->first[0]) std::snprintf(warning_sink->first, sizeof(warning_sink->first), "%s", message);
    }
}
mjfCollision default_convex_collision = nullptr;
bool valid_contact(const mjModel* m, const mjData* d, const mjContact& contact, int first, int second, mjtNum margin) {
    mjtNum radii[2] = {m->geom_rbound[first], m->geom_rbound[second]};
    for (int axis = 0; axis < 3; ++axis) {
        mjtNum a = d->geom_xpos[3*first+axis], b = d->geom_xpos[3*second+axis];
        mjtNum low = std::min(a-radii[0], b-radii[1]), high = std::max(a+radii[0], b+radii[1]);
        mjtNum tolerance = std::max(margin, mjtNum(0)) + 64*std::numeric_limits<mjtNum>::epsilon()*(1+std::max(std::abs(low), std::abs(high)));
        if (!std::isfinite(contact.pos[axis]) || contact.pos[axis] < low-tolerance || contact.pos[axis] > high+tolerance) return false;
    }
    return true;
}
int convex_collision(const mjModel* m, mjData* d, mjContact* contacts, int first, int second, mjtNum margin) {
    int count = default_convex_collision(m, d, contacts, first, second, margin);
    bool invalid = false;
    for (int i = 0; i < count; ++i) invalid |= !valid_contact(m, d, contacts[i], first, second, margin);
    if (!invalid) return count;
    // The captured 3.8.0 native-CCD failure generated a 2e9 m contact between
    // two meshes whose centers were within 7 m; a second failure involved a
    // terrain box and a mesh. Both use the same convex routine. Recompute only
    // the invalid pair with
    // libccd. A shallow C model copy changes no shared options or integration.
    mjModel legacy = *m;
    legacy.opt.disableflags |= mjDSBL_NATIVECCD;
    count = default_convex_collision(&legacy, d, contacts, first, second, margin);
    for (int i = 0; i < count; ++i) if (!valid_contact(m, d, contacts[i], first, second, margin)) {
        // Still inside the caller's protected MuJoCo C stack; never throw C++ here.
        mju_error("Invalid convex contact after libccd retry");
    }
    if (warning_sink) ++warning_sink->collision_fallbacks;
    return count;
}
template<class F> auto mjcall(F&& call) -> decltype(call()) {
    static_assert(std::is_trivially_destructible_v<F>);
    std::jmp_buf target;
    auto* previous = error_target;
    error_target = &target;
    if (setjmp(target) == 0) {
        if constexpr (std::is_void_v<decltype(call())>) {
            call(); error_target = previous; return;
        } else {
            auto result = call();
            static_assert(std::is_trivially_destructible_v<decltype(result)>);
            error_target = previous; return result;
        }
    }
    error_target = previous;
    throw MujocoError(error_message);
}
// Cleanup must not throw from a destructor, including during error unwinding.
template<class F> void cleanup(F call) noexcept {
    try { mjcall(call); }
    catch (const std::exception& e) {
        if (!cleanup_message[0]) std::snprintf(cleanup_message, sizeof(cleanup_message), "%s", e.what());
    }
}
void delete_data(mjData* p) noexcept { cleanup([&] { mj_deleteData(p); }); }
void delete_model(mjModel* p) noexcept { cleanup([&] { mj_deleteModel(p); }); }
void delete_spec(mjSpec* p) noexcept { cleanup([&] { mj_deleteSpec(p); }); }
void check_cleanup() {
    if (cleanup_message[0]) {
        MujocoError error(cleanup_message); cleanup_message[0] = 0; throw error;
    }
}
struct Binding { int kind; std::vector<int> ids; std::vector<mjtNum> buffer; };
struct World {
    mjModel* model = nullptr;
    mjData* data = nullptr;
    WarningSink warnings;
    std::vector<Binding> bindings;
    std::vector<mjtNum> checkpoint;
    bool checkpoint_valid = false;
    bool robust_options = false;
    bool kinematics_dirty = true;
    uint64_t warning_totals[mjNWARNING] = {};
    int forced_errors = 0;
    int forced_forward_errors = 0;
    char forced_message[1024] = {};
    bool finite_integration() const {
        auto good = [](mjtNum x) { return std::isfinite(x) && std::abs(x) <= mjMAXVAL; };
        return std::all_of(data->qpos, data->qpos + model->nq, good)
            && std::all_of(data->qvel, data->qvel + model->nv, good);
    }
    void save_checkpoint() {
        checkpoint.resize(mjcall([&] { return mj_stateSize(model, mjSTATE_INTEGRATION); }));
        mjcall([&] { mj_getState(model, data, checkpoint.data(), mjSTATE_INTEGRATION); });
        checkpoint_valid = true;
    }
    void accumulate_warnings() {
        if (data) for (int i = 0; i < mjNWARNING; ++i) warning_totals[i] += data->warning[i].number;
    }
    void dispose() noexcept {
        if (data) { delete_data(data); data = nullptr; }
        if (model) { delete_model(model); model = nullptr; }
    }
    ~World() { dispose(); }
};

void forward(World& w) {
    mjcall([&] { mj_forward(w.model, w.data); });
    if (w.forced_forward_errors > 0) {
        --w.forced_forward_errors;
        mjcall([&] { mju_error("%s", w.forced_message); });
    }
}

void fail(JNIEnv* env, const char* type, const std::string& message) {
    jclass cls = env->FindClass(type);
    if (cls) env->ThrowNew(cls, message.c_str());
}
void invalid(JNIEnv* env, const std::string& message) { fail(env, "java/lang/IllegalArgumentException", message); }
World* world(JNIEnv* env, jlong handle, bool require_model = true) {
    auto* w = reinterpret_cast<World*>(static_cast<intptr_t>(handle));
    if (!w || (require_model && (!w->model || !w->data))) {
        fail(env, "java/lang/IllegalStateException", "MuJoCo world is closed or has no compiled scene");
        return nullptr;
    }
    cleanup_message[0] = 0;
    warning_sink = &w->warnings;
    return w;
}
std::string string(JNIEnv* env, jstring value) {
    if (!value) { fail(env, "java/lang/NullPointerException", "MuJoCo name cannot be null"); return {}; }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}
std::vector<std::string> strings(JNIEnv* env, jobjectArray values) {
    std::vector<std::string> result;
    if (!values) { fail(env, "java/lang/NullPointerException", "MuJoCo names cannot be null"); return result; }
    const int count = env->GetArrayLength(values);
    result.reserve(count);
    for (int i = 0; i < count && !env->ExceptionCheck(); ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(values, i));
        result.push_back(string(env, item));
        if (item) env->DeleteLocalRef(item);
    }
    return result;
}
int object(JNIEnv* env, World* w, mjtObj kind, const std::string& name) {
    int id = mjcall([&] { return mj_name2id(w->model, kind, name.c_str()); });
    if (id < 0) invalid(env, "Unknown MuJoCo object: " + name);
    return id;
}
int free_joint(JNIEnv* env, World* w, jstring name) {
    const std::string text = string(env, name);
    if (env->ExceptionCheck()) return -1;
    const int body = object(env, w, mjOBJ_BODY, text);
    if (body < 0) return -1;
    if (body == 0) { invalid(env, "World body has no free root joint"); return -1; }
    const int first = w->model->body_jntadr[body];
    for (int j = first; j < first + w->model->body_jntnum[body]; ++j) {
        if (w->model->jnt_type[j] == mjJNT_FREE) return j;
    }
    invalid(env, "Body has no free root joint: " + text);
    return -1;
}
int qwidth(int type) { return type == mjJNT_FREE ? 7 : type == mjJNT_BALL ? 4 : 1; }
int vwidth(int type) { return type == mjJNT_FREE ? 6 : type == mjJNT_BALL ? 3 : 1; }
jdoubleArray array(JNIEnv* env, const mjtNum* data, size_t size) {
    if (size > static_cast<size_t>(std::numeric_limits<jsize>::max())) {
        fail(env, "java/lang/OutOfMemoryError", "MuJoCo result exceeds JVM array size"); return nullptr;
    }
    jdoubleArray result = env->NewDoubleArray(static_cast<jsize>(size));
    if (result && size) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(size), data);
    return result;
}
std::vector<mjtNum> numbers(JNIEnv* env, jdoubleArray values, size_t size) {
    if (!values || static_cast<size_t>(env->GetArrayLength(values)) != size) {
        invalid(env, "MuJoCo value array has an incorrect length"); return {};
    }
    std::vector<mjtNum> result(size);
    if (size) env->GetDoubleArrayRegion(values, 0, static_cast<jsize>(size), result.data());
    if (!env->ExceptionCheck() && !std::all_of(result.begin(), result.end(), [](mjtNum x) { return std::isfinite(x); })) {
        invalid(env, "MuJoCo values must be finite");
    }
    return result;
}

// Explicit little-endian snapshots name integration-state segments rather than numeric IDs.
// Time is scene-owned. Only empty-prefix snapshots include global userdata.
enum StateKind : uint32_t { QPOS = 1, QVEL, WARMSTART, QFRC, CTRL, ACT, XFRC, MOCAP_POS,
                           MOCAP_QUAT, EQ_ACTIVE, ACT_HISTORY, SENSOR_HISTORY, PLUGIN, USERDATA };
struct Segment { uint32_t kind; uint32_t type; std::string name; std::vector<mjtNum> values; };
struct View { mjtNum* data = nullptr; int size = 0; uint32_t type = 0; mjtByte* byte = nullptr; };
int history_width(const mjModel* m, int address) {
    if (address < 0) return 0;
    int end = static_cast<int>(m->nhistory);
    for (int i = 0; i < m->nu; ++i) if (m->actuator_historyadr[i] > address) end = std::min(end, m->actuator_historyadr[i]);
    for (int i = 0; i < m->nsensor; ++i) if (m->sensor_historyadr[i] > address) end = std::min(end, m->sensor_historyadr[i]);
    return end - address;
}
View view(World& w, uint32_t kind, const std::string& name) {
    mjModel* m = w.model; mjData* d = w.data;
    int object_type;
    switch (kind) {
        case QPOS: case QVEL: case WARMSTART: case QFRC: object_type = mjOBJ_JOINT; break;
        case CTRL: case ACT: case ACT_HISTORY: object_type = mjOBJ_ACTUATOR; break;
        case XFRC: case MOCAP_POS: case MOCAP_QUAT: object_type = mjOBJ_BODY; break;
        case EQ_ACTIVE: object_type = mjOBJ_EQUALITY; break;
        case SENSOR_HISTORY: object_type = mjOBJ_SENSOR; break;
        case PLUGIN: object_type = mjOBJ_PLUGIN; break;
        case USERDATA: return {d->userdata, static_cast<int>(m->nuserdata), 0, nullptr};
        default: return {};
    }
    const int id = mjcall([&] { return mj_name2id(m, object_type, name.c_str()); });
    if (id < 0) return {};
    const int type = object_type == mjOBJ_JOINT ? m->jnt_type[id] : 0;
    switch (kind) {
        case QPOS: return {d->qpos + m->jnt_qposadr[id], qwidth(type), static_cast<uint32_t>(type), nullptr};
        case QVEL: return {d->qvel + m->jnt_dofadr[id], vwidth(type), static_cast<uint32_t>(type), nullptr};
        case WARMSTART: return {d->qacc_warmstart + m->jnt_dofadr[id], vwidth(type), static_cast<uint32_t>(type), nullptr};
        case QFRC: return {d->qfrc_applied + m->jnt_dofadr[id], vwidth(type), static_cast<uint32_t>(type), nullptr};
        case CTRL: return {d->ctrl + id, 1, 0, nullptr};
        case ACT: return m->actuator_actadr[id] < 0 ? View{} : View{d->act + m->actuator_actadr[id], m->actuator_actnum[id], 0, nullptr};
        case XFRC: return {d->xfrc_applied + 6*id, 6, 0, nullptr};
        case MOCAP_POS: return m->body_mocapid[id] < 0 ? View{} : View{d->mocap_pos + 3*m->body_mocapid[id], 3, 0, nullptr};
        case MOCAP_QUAT: return m->body_mocapid[id] < 0 ? View{} : View{d->mocap_quat + 4*m->body_mocapid[id], 4, 0, nullptr};
        case EQ_ACTIVE: return {nullptr, 1, 0, d->eq_active + id};
        case ACT_HISTORY: return m->actuator_historyadr[id] < 0 ? View{} : View{d->history + m->actuator_historyadr[id], history_width(m, m->actuator_historyadr[id]), 0, nullptr};
        case SENSOR_HISTORY: return m->sensor_historyadr[id] < 0 ? View{} : View{d->history + m->sensor_historyadr[id], history_width(m, m->sensor_historyadr[id]), 0, nullptr};
        case PLUGIN: return {d->plugin_state + m->plugin_stateadr[id], m->plugin_statenum[id], 0, nullptr};
        default: return {};
    }
}
std::vector<Segment> capture(World& w, const std::string& prefix) {
    std::vector<Segment> result;
    const auto add = [&](uint32_t kind, int object_type, int count) {
        for (int i = 0; i < count; ++i) {
            const char* name = mjcall([&] { return mj_id2name(w.model, object_type, i); });
            if (!name || std::strncmp(name, prefix.c_str(), prefix.size()) != 0) continue;
            View source = view(w, kind, name);
            if (!source.size) continue;
            Segment segment{kind, source.type, name, {}};
            if (source.byte) segment.values.push_back(*source.byte);
            else segment.values.assign(source.data, source.data + source.size);
            result.push_back(std::move(segment));
        }
    };
    for (auto kind : {QPOS, QVEL, WARMSTART, QFRC}) add(kind, mjOBJ_JOINT, static_cast<int>(w.model->njnt));
    for (auto kind : {CTRL, ACT, ACT_HISTORY}) add(kind, mjOBJ_ACTUATOR, static_cast<int>(w.model->nu));
    for (auto kind : {XFRC, MOCAP_POS, MOCAP_QUAT}) add(kind, mjOBJ_BODY, static_cast<int>(w.model->nbody));
    add(EQ_ACTIVE, mjOBJ_EQUALITY, static_cast<int>(w.model->neq));
    add(SENSOR_HISTORY, mjOBJ_SENSOR, static_cast<int>(w.model->nsensor));
    add(PLUGIN, mjOBJ_PLUGIN, static_cast<int>(w.model->nplugin));
    if (prefix.empty() && w.model->nuserdata) {
        Segment segment{USERDATA, 0, "", {}};
        segment.values.assign(w.data->userdata, w.data->userdata + w.model->nuserdata);
        result.push_back(std::move(segment));
    }
    return result;
}
bool compatible(const View& target, const Segment& value) {
    return target.size == static_cast<int>(value.values.size()) && target.type == value.type && (target.data || target.byte);
}
void apply(World& w, const std::vector<Segment>& state) {
    for (const Segment& item : state) {
        View target = view(w, item.kind, item.name);
        if (!compatible(target, item)) continue;
        if (target.byte) *target.byte = item.values[0] != 0;
        else mjcall([&] { return mju_copy(target.data, item.values.data(), target.size); });
    }
}
void restore_integration(World& w, const std::vector<Segment>& state) {
    apply(w, state);
    forward(w);
    // Forward dynamics can update solver/history state. Restore integration inputs as well.
    apply(w, state);
}
void put32(std::vector<uint8_t>& out, uint32_t value) {
    for (int i = 0; i < 4; ++i) out.push_back(static_cast<uint8_t>(value >> (8*i)));
}
std::vector<uint8_t> encode(const std::vector<Segment>& state) {
    std::vector<uint8_t> out{'M','C','S','1'};
    put32(out, static_cast<uint32_t>(state.size()));
    for (const Segment& item : state) {
        put32(out, item.kind); put32(out, item.type); put32(out, static_cast<uint32_t>(item.name.size()));
        out.insert(out.end(), item.name.begin(), item.name.end());
        put32(out, static_cast<uint32_t>(item.values.size()));
        for (double value : item.values) {
            uint64_t bits; std::memcpy(&bits, &value, 8);
            for (int i = 0; i < 8; ++i) out.push_back(static_cast<uint8_t>(bits >> (8*i)));
        }
    }
    return out;
}
class Reader {
    const std::vector<uint8_t>& bytes;
    size_t position = 0;
public:
    explicit Reader(const std::vector<uint8_t>& data) : bytes(data) {}
    void require(size_t count) const {
        if (count > bytes.size() - position) throw std::invalid_argument("Truncated MuJoCo snapshot");
    }
    uint32_t get32() {
        require(4); uint32_t value = 0;
        for (int i = 0; i < 4; ++i) value |= static_cast<uint32_t>(bytes[position++]) << (8*i);
        return value;
    }
    std::string name() {
        uint32_t size = get32();
        if (size > 4096) throw std::invalid_argument("MuJoCo snapshot name is too long");
        require(size);
        std::string value(reinterpret_cast<const char*>(bytes.data()+position), size);
        position += size; return value;
    }
    std::vector<mjtNum> values() {
        uint32_t size = get32();
        if (size > (1u << 20)) throw std::invalid_argument("MuJoCo snapshot value segment is too large");
        if (size > (bytes.size() - position)/8) throw std::invalid_argument("Truncated MuJoCo snapshot values");
        std::vector<mjtNum> result(size);
        for (uint32_t j = 0; j < size; ++j) {
            uint64_t bits = 0;
            for (int i = 0; i < 8; ++i) bits |= static_cast<uint64_t>(bytes[position++]) << (8*i);
            std::memcpy(&result[j], &bits, 8);
            if (!std::isfinite(result[j])) throw std::invalid_argument("MuJoCo snapshot values must be finite");
        }
        return result;
    }
    std::vector<Segment> read() {
        if (get32() != 0x3153434d) throw std::invalid_argument("Unsupported MuJoCo snapshot format");
        const uint32_t count = get32();
        if (count > (1u << 16) || count > (bytes.size()-position)/16) throw std::invalid_argument("Invalid MuJoCo snapshot record count");
        std::vector<Segment> result; result.reserve(count);
        for (uint32_t i = 0; i < count; ++i) {
            uint32_t kind = get32(), type = get32();
            std::string object_name = name();
            result.push_back({kind, type, std::move(object_name), values()});
        }
        if (position != bytes.size()) throw std::invalid_argument("Trailing MuJoCo snapshot bytes");
        return result;
    }
};
void kinematics(World& w) {
    if (!w.kinematics_dirty) return;
    mjcall([&] { return mj_kinematics(w.model, w.data); }); mjcall([&] { return mj_comPos(w.model, w.data); }); mjcall([&] { return mj_comVel(w.model, w.data); });
    w.kinematics_dirty = false;
}
bool descendant(const mjModel* model, int body, int ancestor) {
    for (int current = body; current > 0; current = model->body_parentid[current]) if (current == ancestor) return true;
    return ancestor == 0;
}
bool entity_collider(const mjModel* m, int geom) {
    return geom >= 0 && geom < m->ngeom && m->body_weldid[m->geom_bodyid[geom]] != 0
        && (m->geom_contype[geom] || m->geom_conaffinity[geom])
        && m->geom_type[geom] >= mjGEOM_SPHERE && m->geom_type[geom] <= mjGEOM_MESH;
}
void impulse_basis(World& w, int body, const mjtNum* point, const mjtNum* direction,
                   std::vector<mjtNum>& generalized, std::vector<mjtNum>& change) {
    kinematics(w);
    mjcall([&] { mj_crb(w.model, w.data); });
    mjcall([&] { mj_factorM(w.model, w.data); });
    mjtNum torque[3] = {};
    mjcall([&] { mj_applyFT(w.model, w.data, direction, torque, point, body, generalized.data()); });
    mjcall([&] { mj_solveM(w.model, w.data, change.data(), generalized.data(), 1); });
}
}  // namespace

extern "C" {
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) {
    // Installed exactly once on library load, never swapped while worlds step.
    mju_user_error = on_error;
    mju_user_warning = on_warning;
    default_convex_collision = mjCOLLISIONFUNC[mjGEOM_MESH][mjGEOM_MESH];
    // Cover every dispatch of this exact generic convex routine, including
    // box/mesh. Plane, height-field and specialized primitive routines remain
    // separate; their contact bounds need not satisfy this convex contract.
    if (default_convex_collision) for (int a = 0; a < mjNGEOMTYPES; ++a) {
        for (int b = 0; b < mjNGEOMTYPES; ++b) {
            if (mjCOLLISIONFUNC[a][b] == default_convex_collision)
                mjCOLLISIONFUNC[a][b] = convex_collision;
        }
    }
    return JNI_VERSION_1_8;
}
JNIEXPORT jlong JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nCreate(JNIEnv* env, jclass) try {
    auto* w = new (std::nothrow) World();
    if (!w) fail(env, "java/lang/OutOfMemoryError", "Cannot allocate MuJoCo world");
    return static_cast<jlong>(reinterpret_cast<intptr_t>(w));
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return 0; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return 0; }
JNIEXPORT jstring JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nVersion(JNIEnv* env, jclass) try { return env->NewStringUTF(mjcall([&] { return mj_versionString(); })); } catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nRebuild(
        JNIEnv* env, jclass, jlong handle, jstring xml, jobjectArray paths, jobjectArray roots, jobjectArray prefixes) try {
    World* w = world(env, handle, false); if (!w) return;
    const std::string text = string(env, xml);
    auto files = strings(env, paths), root_names = strings(env, roots), instance_names = strings(env, prefixes);
    if (env->ExceptionCheck()) return;
    if (files.size() != root_names.size() || files.size() != instance_names.size()) { invalid(env, "Robot attachment arrays must have equal lengths"); return; }
    char error[2048] = {};
    using Spec = std::unique_ptr<mjSpec, decltype(&delete_spec)>;
    Spec spec(mjcall([&] { return mj_parseXMLString(text.c_str(), nullptr, error, sizeof(error)); }), delete_spec);
    if (!spec) { invalid(env, error); return; }
    mjcall([&] { return mjs_setDeepCopy(spec.get(), 1); });
    for (size_t i = 0; i < files.size(); ++i) {
        Spec child(mjcall([&] { return mj_parseXML(files[i].c_str(), nullptr, error, sizeof(error)); }), delete_spec);
        if (!child) { invalid(env, error); return; }
        mjsBody* root = mjcall([&] { return mjs_findBody(child.get(), root_names[i].c_str()); });
        if (!root) { invalid(env, "Unknown robot root body: " + root_names[i]); return; }
        mjsBody* parent = mjcall([&] { return mjs_findBody(spec.get(), "world"); });
        mjsFrame* frame = parent ? mjcall([&] { return mjs_addFrame(parent, nullptr); }) : nullptr;
        if (!frame || !mjcall([&] { return mjs_attach(frame->element, root->element, instance_names[i].c_str(), ""); })) { invalid(env, mjcall([&] { return mjs_getError(spec.get()); })); return; }
    }
    std::unique_ptr<mjModel, decltype(&delete_model)> model(mjcall([&] { return mj_compile(spec.get(), nullptr); }), delete_model);
    if (!model) { invalid(env, mjcall([&] { return mjs_getError(spec.get()); })); return; }
    std::unique_ptr<mjData, decltype(&delete_data)> data(mjcall([&] { return mj_makeData(model.get()); }), delete_data);
    if (!data) { fail(env, "java/lang/OutOfMemoryError", "Cannot allocate MuJoCo state"); return; }
    World next; next.model = model.release(); next.data = data.release();
    if (w->robust_options) {
        next.model->opt.solver = mjSOL_PGS;
        next.model->opt.jacobian = mjJAC_SPARSE;
    }
    if (w->model && w->data) { next.data->time = w->data->time; restore_integration(next, capture(*w, "")); }
    else mjcall([&] { return mj_forward(next.model, next.data); });
    w->accumulate_warnings();
    std::swap(w->data, next.data); std::swap(w->model, next.model);
    w->kinematics_dirty = true;
    w->forced_forward_errors = 0;
    w->bindings.clear();
    w->save_checkpoint();
    next.dispose(); spec.reset(); check_cleanup();
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nStep(JNIEnv* env, jclass, jlong handle, jint steps) try {
    World* w = world(env, handle); if (!w) return;
    if (steps < 0 || steps > 100000) { invalid(env, "Substep count must be between 0 and 100000"); return; }
    for (int i = 0; i < steps; ++i) {
        if (w->finite_integration()) w->save_checkpoint();
        int before[mjNWARNING];
        for (int kind = 0; kind < mjNWARNING; ++kind) before[kind] = w->data->warning[kind].number;
        w->kinematics_dirty = true;
        int flags = w->model->opt.disableflags;
        w->model->opt.disableflags |= mjDSBL_AUTORESET;
        try { mjcall([&] { return mj_step(w->model, w->data); }); }
        catch (...) { w->model->opt.disableflags = flags; throw; }
        w->model->opt.disableflags = flags;
        for (int kind : {mjWARN_BADQPOS, mjWARN_BADQVEL, mjWARN_BADQACC}) {
            if (w->data->warning[kind].number > before[kind])
                throw MujocoError("Unstable MuJoCo integration; automatic pose reset prevented (warning kind " + std::to_string(kind) + ")");
        }
        if (!w->finite_integration()) throw MujocoError("Non-finite or huge MuJoCo integration state; restore valid checkpoint");
        if (w->forced_errors > 0) {
            --w->forced_errors;
            mjcall([&] { mju_error("%s", w->forced_message); });
        }
        w->save_checkpoint();
    }
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
JNIEXPORT jdouble JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nScalar(JNIEnv* env, jclass, jlong handle, jint kind, jboolean set, jdouble value) try {
    World* w = world(env, handle); if (!w) return 0;
    mjtNum* target = kind == 0 ? &w->data->time : &w->model->opt.timestep;
    if (set) {
        if (!std::isfinite(value) || (kind == 0 && value < 0) || (kind == 1 && value <= 0)) { invalid(env, "Invalid simulation time or timestep"); return 0; }
        *target = value;
    }
    return *target;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return 0; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return 0; }
JNIEXPORT jint JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nBind(JNIEnv* env, jclass, jlong handle, jint kind, jobjectArray names) try {
    World* w = world(env, handle); if (!w) return -1;
    auto items = strings(env, names); if (env->ExceptionCheck()) return -1;
    Binding binding{kind, {}, {}}; size_t size = 0;
    for (const auto& name : items) {
        int id = object(env, w, kind == 3 ? mjOBJ_BODY : kind == 2 ? mjOBJ_ACTUATOR : mjOBJ_JOINT, name);
        if (id < 0) return -1;
        binding.ids.push_back(id);
        size += kind == 3 ? 7 : kind == 2 ? 1 : kind == 0 ? qwidth(w->model->jnt_type[id]) : vwidth(w->model->jnt_type[id]);
    }
    binding.buffer.resize(size); w->bindings.push_back(std::move(binding));
    return static_cast<jint>(w->bindings.size()-1);
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return -1; }
catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo binding allocation failed"); return -1; }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nBoundValues(JNIEnv* env, jclass, jlong handle, jint id, jdoubleArray values) try {
    World* w = world(env, handle); if (!w) return nullptr;
    if (id < 0 || static_cast<size_t>(id) >= w->bindings.size()) { invalid(env, "Stale MuJoCo name binding"); return nullptr; }
    auto& binding = w->bindings[id];
    if (values) {
        if (static_cast<size_t>(env->GetArrayLength(values)) != binding.buffer.size()) { invalid(env, "MuJoCo value array has an incorrect length"); return nullptr; }
        env->GetDoubleArrayRegion(values, 0, static_cast<jsize>(binding.buffer.size()), binding.buffer.data());
        if (env->ExceptionCheck()) return nullptr;
        if (!std::all_of(binding.buffer.begin(), binding.buffer.end(), [](mjtNum x) { return std::isfinite(x); })) { invalid(env, "MuJoCo values must be finite"); return nullptr; }
    }
    if (binding.kind == 3) kinematics(*w);
    size_t offset = 0;
    for (int object_id : binding.ids) {
        if (binding.kind == 3) {
            mjcall([&] { mju_copy(binding.buffer.data()+offset, w->data->xpos+3*object_id, 3); });
            mjcall([&] { mju_copy(binding.buffer.data()+offset+3, w->data->xquat+4*object_id, 4); });
            offset += 7;
        } else {
            int width = binding.kind == 2 ? 1 : binding.kind == 0 ? qwidth(w->model->jnt_type[object_id]) : vwidth(w->model->jnt_type[object_id]);
            mjtNum* target = binding.kind == 2 ? w->data->ctrl+object_id : binding.kind == 0 ? w->data->qpos+w->model->jnt_qposadr[object_id] : w->data->qvel+w->model->jnt_dofadr[object_id];
            if (values) mjcall([&] { mju_copy(target, binding.buffer.data()+offset, width); });
            else mjcall([&] { mju_copy(binding.buffer.data()+offset, target, width); });
            offset += width;
        }
    }
    if (values) {
        if (binding.kind != 2) w->kinematics_dirty = true;
        if (binding.kind == 0) mjcall([&] { mj_normalizeQuat(w->model, w->data->qpos); });
        if (binding.kind != 2) forward(*w);
        return nullptr;
    }
    return array(env, binding.buffer.data(), binding.buffer.size());
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; }
catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo binding allocation failed"); return nullptr; }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nSensor(JNIEnv* env, jclass, jlong handle, jstring name) try {
    World* w = world(env, handle); if (!w) return nullptr;
    const std::string key = string(env, name); if (env->ExceptionCheck()) return nullptr;
    int id = object(env, w, mjOBJ_SENSOR, key); if (id < 0) return nullptr;
    return array(env, w->data->sensordata + w->model->sensor_adr[id], w->model->sensor_dim[id]);
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nBodyVelocity(JNIEnv* env, jclass, jlong handle, jstring name) try {
    World* w = world(env, handle); if (!w) return nullptr;
    const std::string key = string(env, name); if (env->ExceptionCheck()) return nullptr;
    int id = object(env, w, mjOBJ_BODY, key); if (id < 0) return nullptr;
    kinematics(*w);
    mjtNum spatial[6]; mjcall([&] { return mj_objectVelocity(w->model, w->data, mjOBJ_BODY, id, spatial, 0); });
    mjtNum result[6] = {spatial[3], spatial[4], spatial[5], spatial[0], spatial[1], spatial[2]};
    return array(env, result, 6);
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT jbyteArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nSnapshot(JNIEnv* env, jclass, jlong handle, jstring prefix) try {
    World* w = world(env, handle); if (!w) return nullptr;
    const std::string key = string(env, prefix); if (env->ExceptionCheck()) return nullptr;
    auto bytes = encode(capture(*w, key));
    if (bytes.size() > static_cast<size_t>(std::numeric_limits<jsize>::max())) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo snapshot exceeds JVM array size"); return nullptr; }
    jbyteArray result = env->NewByteArray(static_cast<jsize>(bytes.size()));
    if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<const jbyte*>(bytes.data()));
    return result;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nRestore(JNIEnv* env, jclass, jlong handle, jbyteArray snapshot) try {
    World* w = world(env, handle); if (!w) return;
    if (!snapshot) { fail(env, "java/lang/NullPointerException", "Snapshot cannot be null"); return; }
    std::vector<uint8_t> bytes(env->GetArrayLength(snapshot));
    if (!bytes.empty()) env->GetByteArrayRegion(snapshot, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return;
    try {
        auto state = Reader(bytes).read();
        for (const Segment& item : state) if (!compatible(view(*w, item.kind, item.name), item)) throw std::invalid_argument("Snapshot model mismatch: " + item.name);
        w->kinematics_dirty = true;
        restore_integration(*w, state);
    } catch (const std::invalid_argument& error) { invalid(env, error.what()); }
      catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo snapshot allocation failed"); }
      catch (const MujocoError&) { throw; }
      catch (const std::exception& error) { invalid(env, error.what()); }
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nState(JNIEnv* env, jclass, jlong handle, jstring name) try {
    World* w = world(env, handle); if (!w) return nullptr;
    int joint = free_joint(env, w, name); if (joint < 0) return nullptr;
    const int p = w->model->jnt_qposadr[joint], v = w->model->jnt_dofadr[joint];
    mjtNum values[13]; mjcall([&] { return mju_copy(values, w->data->qpos+p, 7); }); mjcall([&] { return mju_copy(values+7, w->data->qvel+v, 6); });
    return array(env, values, 13);
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nSetState(JNIEnv* env, jclass, jlong handle, jstring name, jdoubleArray state) try {
    World* w = world(env, handle); if (!w) return;
    auto values = numbers(env, state, 13); if (env->ExceptionCheck()) return;
    int joint = free_joint(env, w, name); if (joint < 0) return;
    const int p = w->model->jnt_qposadr[joint], v = w->model->jnt_dofadr[joint];
    w->kinematics_dirty = true;
    mjcall([&] { return mju_copy(w->data->qpos+p, values.data(), 7); }); mjcall([&] { return mju_normalize4(w->data->qpos+p+3); });
    mjcall([&] { return mju_copy(w->data->qvel+v, values.data()+7, 6); }); forward(*w);
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nExternalWrench(JNIEnv* env, jclass, jlong handle, jstring name, jdoubleArray force_torque) try {
    World* w = world(env, handle); if (!w) return;
    const std::string key = string(env, name); if (env->ExceptionCheck()) return;
    int body = object(env, w, mjOBJ_BODY, key); if (body < 0) return;
    auto values = numbers(env, force_torque, 6); if (env->ExceptionCheck()) return;
    mjcall([&] { return mju_copy(w->data->xfrc_applied+6*body, values.data(), 6); });
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nContactWrench(JNIEnv* env, jclass, jlong handle, jstring name) try {
    World* w = world(env, handle); if (!w) return nullptr;
    const std::string key = string(env, name); if (env->ExceptionCheck()) return nullptr;
    int body = object(env, w, mjOBJ_BODY, key); if (body < 0) return nullptr;
    mjtNum result[6] = {};
    for (int i = 0; i < w->data->ncon; ++i) {
        const mjContact& contact = w->data->contact[i];
        if (contact.geom[0] < 0 || contact.geom[1] < 0) continue;
        const bool first = descendant(w->model, w->model->geom_bodyid[contact.geom[0]], body);
        const bool second = descendant(w->model, w->model->geom_bodyid[contact.geom[1]], body);
        if (first == second) continue;
        mjtNum local[6], force[3], torque[3], arm[3], moment[3];
        mjcall([&] { return mj_contactForce(w->model, w->data, i, local); });
        mjcall([&] { return mju_mulMatTVec(force, contact.frame, local, 3, 3); });
        mjcall([&] { return mju_mulMatTVec(torque, contact.frame, local+3, 3, 3); });
        const mjtNum sign = second ? 1 : -1;
        mjcall([&] { return mju_scl3(force, force, sign); }); mjcall([&] { return mju_scl3(torque, torque, sign); });
        mjcall([&] { return mju_sub3(arm, contact.pos, w->data->xipos+3*body); }); mjcall([&] { return mju_cross(moment, arm, force); });
        mjcall([&] { return mju_addTo3(result, force); }); mjcall([&] { return mju_addTo3(result+3, torque); }); mjcall([&] { return mju_addTo3(result+3, moment); });
    }
    return array(env, result, 6);
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nContactWrenchBetween(
        JNIEnv* env, jclass, jlong handle, jstring firstName, jstring secondName) try {
    World* w = world(env, handle); if (!w) return nullptr;
    const std::string firstKey = string(env, firstName), secondKey = string(env, secondName);
    if (env->ExceptionCheck()) return nullptr;
    int first = object(env, w, mjOBJ_BODY, firstKey); if (first < 0) return nullptr;
    int second = object(env, w, mjOBJ_BODY, secondKey); if (second < 0) return nullptr;
    mjtNum result[6] = {};
    for (int i = 0; i < w->data->ncon; ++i) {
        const mjContact& contact = w->data->contact[i];
        if (contact.geom[0] < 0 || contact.geom[1] < 0) continue;
        int body0 = w->model->geom_bodyid[contact.geom[0]], body1 = w->model->geom_bodyid[contact.geom[1]];
        bool onFirst0 = descendant(w->model, body0, first), onFirst1 = descendant(w->model, body1, first);
        if (onFirst0 == onFirst1) continue;
        if (!descendant(w->model, onFirst0 ? body1 : body0, second)) continue;
        mjtNum local[6], force[3], torque[3], arm[3], moment[3];
        mjcall([&] { return mj_contactForce(w->model, w->data, i, local); });
        mjcall([&] { return mju_mulMatTVec(force, contact.frame, local, 3, 3); });
        mjcall([&] { return mju_mulMatTVec(torque, contact.frame, local+3, 3, 3); });
        mjtNum sign = onFirst1 ? 1 : -1;
        mjcall([&] { return mju_scl3(force, force, sign); }); mjcall([&] { return mju_scl3(torque, torque, sign); });
        mjcall([&] { return mju_sub3(arm, contact.pos, w->data->xipos+3*first); }); mjcall([&] { return mju_cross(moment, arm, force); });
        mjcall([&] { return mju_addTo3(result, force); }); mjcall([&] { return mju_addTo3(result+3, torque); }); mjcall([&] { return mju_addTo3(result+3, moment); });
    }
    return array(env, result, 6);
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nImpulse(JNIEnv* env, jclass, jlong handle, jstring name, jdouble x, jdouble y, jdouble z) try {
    World* w = world(env, handle); if (!w) return;
    int joint = free_joint(env, w, name); if (joint < 0) return;
    if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z)) { invalid(env, "Impulse must be finite"); return; }
    const int body = w->model->jnt_bodyid[joint];
    kinematics(*w);
    // mj_step integrates qpos after its mass factorization. An impulse applies
    // at the current pose, so update both the composite inertia and factor here.
    mjcall([&] { return mj_crb(w->model, w->data); });
    mjcall([&] { return mj_factorM(w->model, w->data); });
    mjtNum force[3] = {x,y,z}, torque[3] = {};
    std::vector<mjtNum> generalized(w->model->nv, 0), change(w->model->nv, 0);
    mjcall([&] { return mj_applyFT(w->model, w->data, force, torque, w->data->xipos+3*body, body, generalized.data()); });
    mjcall([&] { return mj_solveM(w->model, w->data, change.data(), generalized.data(), 1); });
    mjcall([&] { return mju_addTo(w->data->qvel, change.data(), static_cast<int>(w->model->nv)); });
    w->kinematics_dirty = true;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
// Impulse (N*s, world axes) at a world point on any named body: changes qvel by
// M^-1 * J^T * impulse, so an off-centre hit also spins/tips the body or robot.
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nImpulseAt(JNIEnv* env, jclass, jlong handle, jstring name, jdoubleArray impulse_point) try {
    World* w = world(env, handle); if (!w) return;
    const std::string key = string(env, name); if (env->ExceptionCheck()) return;
    int body = object(env, w, mjOBJ_BODY, key); if (body < 0) return;
    auto values = numbers(env, impulse_point, 6); if (env->ExceptionCheck()) return;
    for (double v : values) if (!std::isfinite(v)) { invalid(env, "Impulse and point must be finite"); return; }
    kinematics(*w);
    mjcall([&] { return mj_crb(w->model, w->data); });
    mjcall([&] { return mj_factorM(w->model, w->data); });
    mjtNum force[3] = {values[0], values[1], values[2]}, torque[3] = {}, point[3] = {values[3], values[4], values[5]};
    std::vector<mjtNum> generalized(w->model->nv, 0), change(w->model->nv, 0);
    mjcall([&] { return mj_applyFT(w->model, w->data, force, torque, point, body, generalized.data()); });
    mjcall([&] { return mj_solveM(w->model, w->data, change.data(), generalized.data(), 1); });
    mjcall([&] { return mju_addTo(w->data->qvel, change.data(), static_cast<int>(w->model->nv)); });
    w->kinematics_dirty = true;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nCollisionGeometry(JNIEnv* env, jclass, jlong handle) try {
    World* w = world(env, handle); if (!w) return nullptr;
    const mjModel* m = w->model;
    std::vector<mjtNum> values;
    for (int g = 0; g < m->ngeom; ++g) if (entity_collider(m, g)) {
        values.insert(values.end(), {mjtNum(g), mjtNum(m->geom_bodyid[g]), mjtNum(m->geom_type[g]),
            m->geom_size[3*g], m->geom_size[3*g+1], m->geom_size[3*g+2]});
        int mesh = m->geom_type[g] == mjGEOM_MESH ? m->geom_dataid[g] : -1;
        int graph = mesh < 0 ? -1 : m->mesh_graphadr[mesh];
        int vertices = mesh < 0 ? 0 : graph < 0 ? m->mesh_vertnum[mesh] : m->mesh_graph[graph];
        values.push_back(vertices*3);
        // Use the same compiled convex hull as MuJoCo, without transmitting interior render vertices.
        for (int vertex = 0; vertex < vertices; ++vertex) {
            int local = graph < 0 ? vertex : m->mesh_graph[graph+2+vertices+vertex];
            for (int axis = 0; axis < 3; ++axis) values.push_back(m->mesh_vert[3*(m->mesh_vertadr[mesh]+local)+axis]);
        }
    }
    return array(env, values.data(), values.size());
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nCollisionPoses(JNIEnv* env, jclass, jlong handle) try {
    World* w = world(env, handle); if (!w) return nullptr;
    kinematics(*w);
    std::vector<mjtNum> values;
    for (int g = 0; g < w->model->ngeom; ++g) if (entity_collider(w->model, g)) {
        mjtNum quat[4], velocity[6];
        mjcall([&] { mju_mat2Quat(quat, w->data->geom_xmat+9*g); });
        mjcall([&] { mj_objectVelocity(w->model, w->data, mjOBJ_GEOM, g, velocity, 0); });
        values.insert(values.end(), w->data->geom_xpos+3*g, w->data->geom_xpos+3*g+3);
        values.insert(values.end(), quat, quat+4);
        values.insert(values.end(), velocity+3, velocity+6);
        values.insert(values.end(), velocity, velocity+3);
    }
    return array(env, values.data(), values.size());
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT jobjectArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nColliderKeys(JNIEnv* env, jclass, jlong handle) try {
    World* w = world(env, handle); if (!w) return nullptr;
    std::vector<std::string> keys;
    for (int g = 0; g < w->model->ngeom; ++g) if (entity_collider(w->model, g)) {
        int body = w->model->geom_bodyid[g];
        std::string path;
        for (int b = body; b > 0; b = w->model->body_parentid[b]) {
            const char* name = mjcall([&] { return mj_id2name(w->model, mjOBJ_BODY, b); });
            int ordinal = 0;
            for (int sibling = 1; sibling < b; ++sibling)
                if (w->model->body_parentid[sibling] == w->model->body_parentid[b]) ++ordinal;
            std::string part = name ? std::string(name) : "#" + std::to_string(ordinal);
            path = std::to_string(part.size()) + ":" + part + "/" + path;
        }
        keys.push_back(path + "geom:" + std::to_string(g-w->model->body_geomadr[body]));
    }
    jclass type = env->FindClass("java/lang/String"); if (!type) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(keys.size()), type, nullptr);
    env->DeleteLocalRef(type);
    if (!result) return nullptr;
    for (size_t i = 0; i < keys.size(); ++i) {
        jstring key = env->NewStringUTF(keys[i].c_str());
        if (!key) return nullptr;
        env->SetObjectArrayElement(result, static_cast<jsize>(i), key);
        env->DeleteLocalRef(key);
    }
    return result;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return nullptr; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return nullptr; }
JNIEXPORT jdouble JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nCollideEntity(JNIEnv* env, jclass, jlong handle, jint geom, jdoubleArray contact) try {
    World* w = world(env, handle); if (!w) return 0;
    if (!entity_collider(w->model, geom)) { invalid(env, "Unknown entity collider"); return 0; }
    auto v = numbers(env, contact, 10); if (env->ExceptionCheck()) return 0;
    mjtNum length = std::sqrt(v[3]*v[3]+v[4]*v[4]+v[5]*v[5]);
    if (v[9] <= 0 || std::abs(length-1) > 1e-4) { invalid(env, "Entity mass must be positive and contact normal must be unit length"); return 0; }
    std::vector<mjtNum> jacobian(w->model->nv, 0), change(w->model->nv, 0);
    impulse_basis(*w, w->model->geom_bodyid[geom], v.data(), v.data()+3, jacobian, change);
    mjtNum body_velocity = mjcall([&] { return mju_dot(jacobian.data(), w->data->qvel, static_cast<int>(w->model->nv)); });
    mjtNum relative = v[6]*v[3]+v[7]*v[4]+v[8]*v[5]-body_velocity;
    if (relative >= 0) return 0;
    mjtNum inverse_mass = mjcall([&] { return mju_dot(jacobian.data(), change.data(), static_cast<int>(w->model->nv)); });
    mjtNum impulse = -relative/(1/v[9]+std::max(mjtNum(0), inverse_mass));
    for (int i = 0; i < w->model->nv; ++i) w->data->qvel[i] -= impulse*change[i];
    w->kinematics_dirty = true;
    return impulse;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return 0; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return 0; }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nColliderImpulse(JNIEnv* env, jclass, jlong handle, jint geom, jdoubleArray point_impulse) try {
    World* w = world(env, handle); if (!w) return;
    if (!entity_collider(w->model, geom)) { invalid(env, "Unknown entity collider"); return; }
    auto v = numbers(env, point_impulse, 6); if (env->ExceptionCheck()) return;
    std::vector<mjtNum> generalized(w->model->nv, 0), change(w->model->nv, 0);
    impulse_basis(*w, w->model->geom_bodyid[geom], v.data(), v.data()+3, generalized, change);
    for (int i = 0; i < w->model->nv; ++i) w->data->qvel[i] += change[i];
    w->kinematics_dirty = true;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nRecover(JNIEnv* env, jclass, jlong handle, jboolean recompute) try {
    World* w = world(env, handle); if (!w) return;
    if (!w->checkpoint_valid) { fail(env, "java/lang/IllegalStateException", "No valid native checkpoint"); return; }
    // PGS avoids Newton Hessian factorization and remained stable on the captured
    // F10 match state; CG/dense produced large velocity growth and later BADQACC.
    w->kinematics_dirty = true;
    w->robust_options = true;
    w->model->opt.solver = mjSOL_PGS;
    w->model->opt.jacobian = mjJAC_SPARSE;
    // A fatal solver call may leave an unfinished arena/stack frame. Reset scratch
    // storage, then restore ALL integration inputs (including time and warmstart).
    w->accumulate_warnings();
    mjcall([&] { mj_resetData(w->model, w->data); });
    mjcall([&] { mj_setState(w->model, w->data, w->checkpoint.data(), mjSTATE_INTEGRATION); });
    if (recompute) forward(*w);
    mjcall([&] { mj_setState(w->model, w->data, w->checkpoint.data(), mjSTATE_INTEGRATION); });
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); }
catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); }
JNIEXPORT jlongArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nWarnings(JNIEnv* env, jclass, jlong handle) {
    World* w = world(env, handle); if (!w) return nullptr;
    jlong counts[mjNWARNING + 2];
    for (int i = 0; i < mjNWARNING; ++i) counts[i] = static_cast<jlong>(w->warning_totals[i] + w->data->warning[i].number);
    counts[mjNWARNING] = static_cast<jlong>(w->warnings.callbacks);
    counts[mjNWARNING + 1] = static_cast<jlong>(w->warnings.collision_fallbacks);
    auto result = env->NewLongArray(mjNWARNING + 2);
    if (result) env->SetLongArrayRegion(result, 0, mjNWARNING + 2, counts);
    return result;
}
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nTestError(JNIEnv* env, jclass, jlong handle, jint count, jstring message) try {
    World* w = world(env, handle); if (!w) return;
    auto text = string(env, message); if (env->ExceptionCheck()) return;
    std::snprintf(w->forced_message, sizeof(w->forced_message), "%s", text.c_str());
    if (count == 0) mjcall([&] { mju_error("%s", w->forced_message); });
    else if (count < 0) w->forced_forward_errors = -count;
    else w->forced_errors = count;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); }
catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nTestWarning(JNIEnv* env, jclass, jlong handle, jint kind) try {
    World* w = world(env, handle); if (!w) return;
    if (kind < 0 || kind >= mjNWARNING) { invalid(env, "Unknown warning kind"); return; }
    mjcall([&] { mj_warning(w->data, kind, 0); });
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); }
catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nTestSingular(JNIEnv* env, jclass, jlong handle) try {
    World* w = world(env, handle); if (!w) return;
    std::vector<mjtNum> live(mjcall([&] { return mj_stateSize(w->model, mjSTATE_INTEGRATION); }));
    mjcall([&] { mj_getState(w->model, w->data, live.data(), mjSTATE_INTEGRATION); });
    for (int i = 1; i < w->model->nbody; ++i) {
        w->model->body_mass[i] = 1e-30;
        for (int j = 0; j < 3; ++j) w->model->body_inertia[3*i+j] = 1e-30;
    }
    w->model->opt.solver = mjSOL_NEWTON; w->model->opt.jacobian = mjJAC_SPARSE;
    mjcall([&] { mj_setConst(w->model, w->data); });
    mjcall([&] { mj_setState(w->model, w->data, live.data(), mjSTATE_INTEGRATION); });
    w->kinematics_dirty = true;
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); }
catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nExport(JNIEnv* env, jclass, jlong handle, jstring path) try {
    World* w = world(env, handle); if (!w) return;
    auto prefix = string(env, path); if (env->ExceptionCheck()) return;
    auto model_path = prefix + ".mjb";
    mjcall([&] { mj_saveModel(w->model, model_path.c_str(), nullptr, 0); });
    std::ofstream state(prefix + ".state", std::ios::binary);
    state.write(reinterpret_cast<const char*>(w->checkpoint.data()), w->checkpoint.size() * sizeof(mjtNum));
    if (!state) fail(env, "java/io/IOException", "Cannot save native integration checkpoint");
} catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); }
catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); }
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nLoadFixture(JNIEnv* env, jclass, jlong handle, jstring path) try {
    World* w = world(env, handle, false); if (!w) return;
    auto prefix = string(env, path); if (env->ExceptionCheck()) return;
    auto model_file = prefix + ".mjb";
    std::unique_ptr<mjModel, decltype(&delete_model)> model(mjcall([&] { return mj_loadModel(model_file.c_str(), nullptr); }), delete_model);
    if (!model) { invalid(env, "Cannot load failure fixture model"); return; }
    std::unique_ptr<mjData, decltype(&delete_data)> data(mjcall([&] { return mj_makeData(model.get()); }), delete_data);
    if (!data) { fail(env,"java/lang/OutOfMemoryError","Cannot allocate fixture data"); return; }
    std::vector<mjtNum> state(mjcall([&] { return mj_stateSize(model.get(), mjSTATE_INTEGRATION); }));
    std::ifstream input(prefix+".state", std::ios::binary);
    input.read(reinterpret_cast<char*>(state.data()), state.size()*sizeof(mjtNum));
    if (!input) { invalid(env, "Cannot load failure fixture integration state"); return; }
    mjcall([&] { mj_setState(model.get(), data.get(), state.data(), mjSTATE_INTEGRATION); });
    w->dispose(); w->model=model.release(); w->data=data.release(); w->bindings.clear(); w->kinematics_dirty=true; w->save_checkpoint(); check_cleanup();
} catch (const MujocoError& error) { fail(env,"dev/mujocraft/physics/NativePhysicsException",error.what()); }
catch (const std::bad_alloc&) { fail(env,"java/lang/OutOfMemoryError","Cannot load fixture"); }
JNIEXPORT jdoubleArray JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nDiagnostics(JNIEnv* env, jclass, jlong handle) {
    World* w = world(env, handle); if (!w) return nullptr;
    double velocity=0, position=0;
    for (int i=0; i<w->model->nv; ++i) velocity=std::max(velocity,std::abs(w->data->qvel[i]));
    for (int i=0; i<w->data->ncon; ++i) for (int axis=0;axis<3;++axis) position=std::max(position,std::abs(w->data->contact[i].pos[axis]));
    double values[] = {w->data->time,velocity,position,static_cast<double>(w->data->ncon),static_cast<double>(w->data->nefc),static_cast<double>(w->warnings.collision_fallbacks)};
    return array(env,values,6);
}
JNIEXPORT void JNICALL Java_dev_mujocraft_physics_NativePhysicsWorld_nClose(JNIEnv* env, jclass, jlong handle) try { cleanup_message[0] = 0; warning_sink = nullptr; delete reinterpret_cast<World*>(static_cast<intptr_t>(handle)); check_cleanup(); } catch (const MujocoError& error) { fail(env, "dev/mujocraft/physics/NativePhysicsException", error.what()); return; } catch (const std::bad_alloc&) { fail(env, "java/lang/OutOfMemoryError", "MuJoCo bridge allocation failed"); return; }
}  // extern "C"
