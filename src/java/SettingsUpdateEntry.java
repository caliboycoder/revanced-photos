import com.android.tools.smali.dexlib2.AccessFlags;
import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.builder.BuilderInstruction;
import com.android.tools.smali.dexlib2.builder.BuilderOffsetInstruction;
import com.android.tools.smali.dexlib2.builder.Label;
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11n;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction11x;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21c;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21s;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction22t;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction30t;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction31i;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Field;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.MethodReference;
import com.android.tools.smali.dexlib2.iface.reference.Reference;
import com.android.tools.smali.dexlib2.iface.reference.TypeReference;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableField;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Adds two entries to the Settings screen of Google Photos, each of which opens an activity of this
 * project: "Check for updates" and, right below it, "Pixel settings". Found by structure and resource
 * ids, never by obfuscated names. Run by src/core/updaterHook.ts.
 *
 * The Settings screen is a list of row objects. One of them, the one for the "Internal" destination, is
 * a static field built in a static initializer from a title string id and an icon id, and added to the
 * list only when a developer-only component is present:
 *
 *     ROW = new Row(titleId, ..., Integer.valueOf(iconId), ..., Destination.Internal, ...)
 *     ...
 *     if (developerComponent != null) rows.add(ROW)
 *
 * Tapping a row passes its destination, a constant of an enum, to a handler that switches on it and
 * starts an activity class. The destination "Internal" starts `InternalActivity`, an activity the
 * manifest declares (so its name is not obfuscated). The enum also has a constant that no row uses.
 *
 * The first entry takes three changes:
 *
 * 1. In the static initializer that builds the row (found by its title and icon ids), the icon id is
 *    replaced by --new-icon-res.
 * 2. In the methods of the same class that add the row to the list, the null check right before the read
 *    is removed, so the row is always listed.
 * 3. Every `const-class InternalActivity` outside that activity is changed to --activity. That is the
 *    handler's switch case for the destination. Nothing else starts InternalActivity.
 *
 * The second entry takes three more:
 *
 * 4. Right after the first row is built, the instructions that build it are repeated with another title
 *    (--second-title-res), another icon (--second-icon-res) and the unused constant of the enum as its
 *    destination. The new row is stored in a new static field of the same class.
 * 5. Right after every place that adds the first row to the list, the new row is added too.
 * 6. At the start of the handler, before it looks at the destination's ordinal, a check is added: the
 *    unused constant starts --second-activity, by the same path the other cases take.
 *
 * The title strings are changed in resources.arsc by the caller. Everything is found and tried on
 * copies first; nothing is written unless all six changes apply.
 *
 * Usage: java -cp morphe-cli.jar SettingsUpdateEntry.java --out <dir> --activity Lpkg/Activity;
 *            --old-activity Lcom/.../InternalActivity; --title-res 0x7f1421c8 --icon-res 0x7f080398
 *            --new-icon-res 0x7f0802da --second-activity Lpkg/Other; --second-title-res 0x7f140108
 *            --second-icon-res 0x7f0803d9 <dex>...
 * Prints one JSON line: {"patched":bool,"changes":[...],"notes":[...]}. Exit code 0 when patched,
 * 3 when the code was not found, 4 when a written file fails the check, 2 for bad arguments.
 */
public class SettingsUpdateEntry {
    static final List<String> report = new ArrayList<>();
    static final Set<String> notes = new java.util.LinkedHashSet<>();

    /** The code did not have the shape this tool expects. The message says what was missing. */
    static final class Mismatch extends RuntimeException {
        Mismatch(String message) {
            super(message);
        }
    }

    /** What the tool needs to know to edit the code, found first and then used by every edit. */
    static final class Plan {
        String activity;
        String oldActivity;
        String secondActivity;
        long titleRes;
        long iconRes;
        long newIconRes;
        long secondTitleRes;
        long secondIconRes;
        /** The static field the first row is stored in, and the new field for the second. */
        FieldReference rowField;
        FieldReference newField;
        /** The destination constant of the first row, the unused constant of the same enum, and the enum. */
        FieldReference destination;
        FieldReference freeDestination;
        String enumType;
    }

    /** Where the first row is built. Indexes are into the instruction list of the method. */
    static final class Row {
        String dex;
        String classType;
        String methodKey;
        int blockStart;
        int titleIndex;
        int iconIndex;
        int destIndex;
        int sputIndex;
        FieldReference field;
    }

    /** A method that starts the activity of a destination. */
    static final class Handler {
        String dex;
        String classType;
        String methodKey;
    }

    public static void main(String[] args) throws Exception {
        File outDir = null;
        Plan plan = new Plan();
        plan.titleRes = -1;
        plan.iconRes = -1;
        plan.newIconRes = -1;
        plan.secondTitleRes = -1;
        plan.secondIconRes = -1;
        List<File> inputs = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--out": outDir = new File(args[++i]); break;
                case "--activity": plan.activity = args[++i]; break;
                case "--old-activity": plan.oldActivity = args[++i]; break;
                case "--second-activity": plan.secondActivity = args[++i]; break;
                case "--title-res": plan.titleRes = Long.decode(args[++i]); break;
                case "--icon-res": plan.iconRes = Long.decode(args[++i]); break;
                case "--new-icon-res": plan.newIconRes = Long.decode(args[++i]); break;
                case "--second-title-res": plan.secondTitleRes = Long.decode(args[++i]); break;
                case "--second-icon-res": plan.secondIconRes = Long.decode(args[++i]); break;
                default: inputs.add(new File(args[i]));
            }
        }
        if (outDir == null || plan.activity == null || plan.oldActivity == null || plan.secondActivity == null
                || plan.titleRes < 0 || plan.iconRes < 0 || plan.newIconRes < 0
                || plan.secondTitleRes < 0 || plan.secondIconRes < 0 || inputs.isEmpty()) {
            System.err.println("usage: SettingsUpdateEntry --out <dir> --activity <type> --old-activity <type> --title-res <id> --icon-res <id> --new-icon-res <id>"
                + " --second-activity <type> --second-title-res <id> --second-icon-res <id> <dex>...");
            System.exit(2);
        }
        outDir.mkdirs();

        Map<File, DexBackedDexFile> dexes = new LinkedHashMap<>();
        Map<String, ClassDef> byType = new HashMap<>();
        for (File f : inputs) {
            DexBackedDexFile dex = DexFileFactory.loadDexFile(f, Opcodes.getDefault());
            dexes.put(f, dex);
            for (ClassDef c : dex.getClasses()) byType.put(c.getType(), c);
        }

        // Pass 1: find everything before changing anything.
        List<Row> rows = new ArrayList<>();
        List<Handler> handlers = new ArrayList<>();
        // Constants of a class of its own type (enum constants among them) that code outside the class reads.
        Set<String> readOutside = new HashSet<>();
        int secondTitleUses = 0;
        for (Map.Entry<File, DexBackedDexFile> e : dexes.entrySet()) {
            for (ClassDef c : e.getValue().getClasses()) {
                for (Method m : c.getMethods()) {
                    MethodImplementation impl = m.getImplementation();
                    if (impl == null) continue;
                    List<Instruction> list = new ArrayList<>();
                    for (Instruction i : impl.getInstructions()) list.add(i);
                    Row row = findRow(list, plan.titleRes, plan.iconRes);
                    if (row != null) {
                        row.dex = e.getKey().getName();
                        row.classType = c.getType();
                        row.methodKey = methodKey(m);
                        rows.add(row);
                    }
                    if (!c.getType().equals(plan.oldActivity) && !constClassSites(list, plan.oldActivity).isEmpty()) {
                        Handler h = new Handler();
                        h.dex = e.getKey().getName();
                        h.classType = c.getType();
                        h.methodKey = methodKey(m);
                        handlers.add(h);
                    }
                    for (Instruction ins : list) {
                        if (ins.getOpcode() == Opcode.CONST) {
                            if (((WideLiteralInstruction) ins).getWideLiteral() == plan.secondTitleRes) secondTitleUses++;
                        } else if (ins.getOpcode() == Opcode.SGET_OBJECT) {
                            FieldReference f = (FieldReference) ((ReferenceInstruction) ins).getReference();
                            if (f.getType().equals(f.getDefiningClass()) && !f.getDefiningClass().equals(c.getType())) {
                                readOutside.add(f.getDefiningClass() + "->" + f.getName());
                            }
                        }
                    }
                }
            }
        }
        if (rows.size() != 1) {
            notes.add(rows.isEmpty() ? "settings row: not found" : "settings row: found " + rows.size() + " candidates");
            finish(0);
            return;
        }
        if (handlers.isEmpty()) {
            notes.add("settings row: the handler that starts " + plan.oldActivity + " was not found");
            finish(0);
            return;
        }
        if (handlers.size() != 1) {
            notes.add("settings row: " + handlers.size() + " methods start " + plan.oldActivity);
            finish(0);
            return;
        }
        if (secondTitleUses != 0) {
            notes.add("second row: its title string is used by code (" + secondTitleUses + " places)");
            finish(0);
            return;
        }
        Row row = rows.get(0);
        Handler handler = handlers.get(0);

        // Pass 1b: work out the rest of the plan and try every edit on a copy.
        List<String> listingMethods = new ArrayList<>();
        try {
            ClassDef rowClass = byType.get(row.classType);
            Method rowMethod = findMethod(rowClass, row.methodKey);
            List<Instruction> rowInstructions = new ArrayList<>();
            for (Instruction i : rowMethod.getImplementation().getInstructions()) rowInstructions.add(i);
            plan.rowField = row.field;
            if (!row.field.getDefiningClass().equals(row.classType)) {
                throw new Mismatch("settings row: the field that holds it belongs to another class");
            }
            if (row.blockStart < 0 || row.destIndex < 0) {
                throw new Mismatch("settings row: the code that builds it has an unexpected shape");
            }
            plan.destination = (FieldReference) ((ReferenceInstruction) rowInstructions.get(row.destIndex)).getReference();
            plan.enumType = plan.destination.getDefiningClass();
            ClassDef enumClass = byType.get(plan.enumType);
            if (enumClass == null || !"Ljava/lang/Enum;".equals(enumClass.getSuperclass())) {
                throw new Mismatch("settings row: the destination of the row is not a constant of an enum");
            }
            for (Field f : enumClass.getStaticFields()) {
                if (AccessFlags.ENUM.isSet(f.getAccessFlags()) && f.getType().equals(plan.enumType)
                        && !readOutside.contains(plan.enumType + "->" + f.getName())) {
                    plan.freeDestination = new ImmutableFieldReference(plan.enumType, f.getName(), plan.enumType);
                    break;
                }
            }
            if (plan.freeDestination == null) throw new Mismatch("second row: every destination of " + plan.enumType + " is in use");
            plan.newField = new ImmutableFieldReference(row.classType, "revancedPhotosPixelSettingsRow", row.field.getType());
            for (Field f : rowClass.getFields()) {
                if (f.getName().equals(plan.newField.getName())) throw new Mismatch("second row: " + row.classType + " already has its field");
            }

            editRowMethod(new MutableMethodImplementation(rowMethod.getImplementation()), plan);
            Method handlerMethod = findMethod(byType.get(handler.classType), handler.methodKey);
            editHandler(new MutableMethodImplementation(handlerMethod.getImplementation()), plan);
            for (Method m : rowClass.getMethods()) {
                MethodImplementation impl = m.getImplementation();
                if (impl == null) continue;
                List<Instruction> list = new ArrayList<>();
                for (Instruction i : impl.getInstructions()) list.add(i);
                if (fieldReads(list, plan.rowField).isEmpty()) continue;
                if (editListing(new MutableMethodImplementation(impl), plan, false) > 0) listingMethods.add(methodKey(m));
            }
            if (listingMethods.isEmpty()) throw new Mismatch("settings row: nothing adds the row to a list");
        } catch (Mismatch mismatch) {
            notes.add(mismatch.getMessage());
            finish(0);
            return;
        }

        // Pass 2: change the classes involved.
        int patchedFiles = 0;
        int guards = 0;
        for (Map.Entry<File, DexBackedDexFile> e : dexes.entrySet()) {
            DexBackedDexFile dex = e.getValue();
            String dexName = e.getKey().getName();
            Map<String, ClassDef> replaced = new LinkedHashMap<>();
            for (ClassDef c : dex.getClasses()) {
                boolean isRowClass = c.getType().equals(row.classType);
                List<Method> methods = new ArrayList<>();
                boolean changed = false;
                for (Method m : c.getMethods()) {
                    MethodImplementation impl = m.getImplementation();
                    if (impl == null) { methods.add(m); continue; }
                    String key = methodKey(m);
                    boolean isRowMethod = isRowClass && key.equals(row.methodKey);
                    boolean isHandler = c.getType().equals(handler.classType) && key.equals(handler.methodKey);
                    boolean isListing = isRowClass && listingMethods.contains(key);
                    if (!isRowMethod && !isHandler && !isListing) { methods.add(m); continue; }

                    MutableMethodImplementation mut = new MutableMethodImplementation(impl);
                    if (isRowMethod) {
                        editRowMethod(mut, plan);
                        report.add("{\"row\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + dexName + "\"}");
                    }
                    if (isHandler) {
                        editHandler(mut, plan);
                        report.add("{\"handler\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + dexName + "\"}");
                        report.add("{\"dispatch\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + dexName + "\"}");
                    }
                    if (isListing) {
                        int removed = editListing(mut, plan, true);
                        guards += removed;
                        report.add("{\"listing\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + dexName + "\"}");
                        if (removed > 0) report.add("{\"guard\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + dexName + "\"}");
                    }
                    methods.add(withImplementation(m, mut));
                    changed = true;
                }
                if (isRowClass) {
                    List<Field> fields = new ArrayList<>();
                    for (Field f : c.getFields()) fields.add(f);
                    int flags = 0;
                    for (Field f : fields) if (f.getName().equals(plan.rowField.getName())) flags = f.getAccessFlags();
                    fields.add(new ImmutableField(c.getType(), plan.newField.getName(), plan.newField.getType(), flags, null,
                        Collections.emptyList(), Collections.emptySet()));
                    replaced.put(c.getType(), withMembers(c, fields, methods));
                } else if (changed) {
                    replaced.put(c.getType(), withMembers(c, c.getFields(), methods));
                }
            }
            if (replaced.isEmpty()) continue;
            DexPool pool = new DexPool(dex.getOpcodes());
            for (ClassDef c : dex.getClasses()) pool.internClass(replaced.getOrDefault(c.getType(), c));
            File written = new File(outDir, e.getKey().getName());
            pool.writeTo(new FileDataStore(written));
            verifyOutput(written, replaced.keySet());
            patchedFiles++;
        }
        if (guards == 0) notes.add("settings row: no null check guards the row; it is listed as built");
        finish(patchedFiles);
    }

    static void finish(int patchedFiles) {
        String json = "{\"patched\":" + (patchedFiles > 0) + ",\"changes\":[" + String.join(",", report) + "],\"notes\":" + json(new ArrayList<>(notes)) + "}";
        System.out.println(json);
        System.exit(patchedFiles > 0 ? 0 : 3);
    }

    // ---- finding ---------------------------------------------------------------------------------------

    /**
     * The row is built by a method that loads the title id and, within a few instructions, the icon id,
     * then stores the new object in a static field of its own class. The instructions from the
     * `new-instance` of the row to that store are the block that builds it; the one `sget-object` of a
     * constant of its own type in it loads the destination.
     */
    static Row findRow(List<? extends Instruction> list, long titleRes, long iconRes) {
        for (int t = 0; t < list.size(); t++) {
            if (!isConst(list.get(t), titleRes)) continue;
            int icon = -1;
            for (int k = Math.max(0, t - 12); k < Math.min(list.size(), t + 12); k++) {
                if (k != t && isConst(list.get(k), iconRes)) icon = k;
            }
            if (icon < 0) continue;
            for (int k = t + 1; k < Math.min(list.size(), t + 6); k++) {
                Instruction ins = list.get(k);
                if (ins.getOpcode() == Opcode.SPUT_OBJECT) {
                    Row row = new Row();
                    row.titleIndex = t;
                    row.iconIndex = icon;
                    row.sputIndex = k;
                    row.field = (FieldReference) ((ReferenceInstruction) ins).getReference();
                    row.blockStart = -1;
                    row.destIndex = -1;
                    Instruction ctor = list.get(k - 1);
                    if (ctor.getOpcode() == Opcode.INVOKE_DIRECT_RANGE || ctor.getOpcode() == Opcode.INVOKE_DIRECT) {
                        MethodReference ref = (MethodReference) ((ReferenceInstruction) ctor).getReference();
                        if (ref.getName().equals("<init>")) {
                            for (int b = Math.min(t, icon) - 1; b >= 0; b--) {
                                Instruction cand = list.get(b);
                                if (cand.getOpcode() == Opcode.NEW_INSTANCE
                                        && ((TypeReference) ((ReferenceInstruction) cand).getReference()).getType().equals(ref.getDefiningClass())) {
                                    row.blockStart = b;
                                    break;
                                }
                                if (cand.getOpcode() == Opcode.SPUT_OBJECT || cand.getOpcode() == Opcode.RETURN_VOID) break;
                            }
                        }
                    }
                    if (row.blockStart >= 0) {
                        int found = 0;
                        for (int b = row.blockStart; b < k; b++) {
                            Instruction cand = list.get(b);
                            if (cand.getOpcode() != Opcode.SGET_OBJECT) continue;
                            FieldReference f = (FieldReference) ((ReferenceInstruction) cand).getReference();
                            if (f.getType().equals(f.getDefiningClass())) {
                                row.destIndex = b;
                                found++;
                            }
                        }
                        if (found != 1) row.destIndex = -1;
                    }
                    return row;
                }
            }
        }
        return null;
    }

    static boolean isConst(Instruction ins, long value) {
        return ins.getOpcode() == Opcode.CONST && ((WideLiteralInstruction) ins).getWideLiteral() == value;
    }

    static List<Integer> constClassSites(List<? extends Instruction> list, String type) {
        List<Integer> sites = new ArrayList<>();
        for (int index = 0; index < list.size(); index++) {
            Instruction ins = list.get(index);
            if (ins.getOpcode() == Opcode.CONST_CLASS
                    && ((TypeReference) ((ReferenceInstruction) ins).getReference()).getType().equals(type)) {
                sites.add(index);
            }
        }
        return sites;
    }

    static List<Integer> fieldReads(List<? extends Instruction> list, FieldReference field) {
        List<Integer> reads = new ArrayList<>();
        for (int index = 0; index < list.size(); index++) {
            Instruction ins = list.get(index);
            if (ins.getOpcode() == Opcode.SGET_OBJECT && sameField((FieldReference) ((ReferenceInstruction) ins).getReference(), field)) {
                reads.add(index);
            }
        }
        return reads;
    }

    static boolean sameField(Reference ref, FieldReference field) {
        if (!(ref instanceof FieldReference)) return false;
        FieldReference f = (FieldReference) ref;
        return f.getDefiningClass().equals(field.getDefiningClass()) && f.getName().equals(field.getName());
    }

    static String methodKey(Method m) {
        return m.getName() + m.getParameterTypes() + m.getReturnType();
    }

    static Method findMethod(ClassDef c, String key) {
        for (Method m : c.getMethods()) if (methodKey(m).equals(key)) return m;
        throw new Mismatch("method " + key + " of " + c.getType() + " not found");
    }

    // ---- editing ---------------------------------------------------------------------------------------

    /**
     * The static initializer: the first row gets its new icon, and the instructions that build it are
     * repeated right after it for the second row.
     */
    static void editRowMethod(MutableMethodImplementation mut, Plan plan) {
        List<BuilderInstruction> list = mut.getInstructions();
        Row row = findRow(list, plan.titleRes, plan.iconRes);
        if (row == null || row.blockStart < 0 || row.destIndex < 0) {
            throw new Mismatch("settings row: the code that builds it has an unexpected shape");
        }
        for (int i = row.blockStart + 1; i <= row.sputIndex; i++) {
            if (!list.get(i).getLocation().getLabels().isEmpty()) {
                throw new Mismatch("settings row: something jumps into the middle of the code that builds it");
            }
        }
        List<BuilderInstruction> copy = copyBlock(list.subList(row.blockStart, row.sputIndex + 1), plan);

        BuilderInstruction old = list.get(row.iconIndex);
        mut.replaceInstruction(row.iconIndex, new BuilderInstruction31i(Opcode.CONST, ((OneRegisterInstruction) old).getRegisterA(), (int) plan.newIconRes));
        int at = row.sputIndex + 1;
        for (BuilderInstruction ins : copy) mut.addInstruction(at++, ins);
    }

    /**
     * Copies the instructions that build a row, with the second row's title and icon, the unused
     * destination, and the new field in place of the old. Only the few kinds of instruction such a block
     * is made of are accepted. The copy runs right after the original, so it has to give the same row
     * from the same registers: it may not read a register that the block also writes, unless the block
     * wrote it first.
     */
    static List<BuilderInstruction> copyBlock(List<BuilderInstruction> block, Plan plan) {
        Set<Integer> written = new HashSet<>();
        Set<Integer> external = new HashSet<>();
        List<BuilderInstruction> out = new ArrayList<>();
        for (BuilderInstruction ins : block) {
            for (int reg : registersRead(ins)) if (!written.contains(reg)) external.add(reg);
            for (int reg : registersWritten(ins)) written.add(reg);
            out.add(copy(ins, plan));
        }
        for (int reg : external) {
            if (written.contains(reg)) throw new Mismatch("settings row: the code that builds it reads v" + reg + " before it sets it");
        }
        return out;
    }

    static List<Integer> registersRead(BuilderInstruction ins) {
        List<Integer> regs = new ArrayList<>();
        switch (ins.getFormat()) {
            case Format21c:
                if (ins.getOpcode() == Opcode.SPUT_OBJECT) regs.add(((OneRegisterInstruction) ins).getRegisterA());
                break;
            case Format35c: {
                FiveRegisterInstruction f = (FiveRegisterInstruction) ins;
                int[] r = {f.getRegisterC(), f.getRegisterD(), f.getRegisterE(), f.getRegisterF(), f.getRegisterG()};
                for (int k = 0; k < f.getRegisterCount(); k++) regs.add(r[k]);
                break;
            }
            case Format3rc: {
                RegisterRangeInstruction r = (RegisterRangeInstruction) ins;
                for (int k = 0; k < r.getRegisterCount(); k++) regs.add(r.getStartRegister() + k);
                break;
            }
            default:
                break;
        }
        return regs;
    }

    static List<Integer> registersWritten(BuilderInstruction ins) {
        List<Integer> regs = new ArrayList<>();
        switch (ins.getFormat()) {
            case Format21c:
                if (ins.getOpcode() != Opcode.SPUT_OBJECT) regs.add(((OneRegisterInstruction) ins).getRegisterA());
                break;
            case Format31i:
            case Format11n:
            case Format21s:
            case Format11x:
                regs.add(((OneRegisterInstruction) ins).getRegisterA());
                break;
            default:
                break;
        }
        return regs;
    }

    static BuilderInstruction copy(BuilderInstruction ins, Plan plan) {
        Opcode op = ins.getOpcode();
        switch (ins.getFormat()) {
            case Format21c: {
                if (op != Opcode.NEW_INSTANCE && op != Opcode.SGET_OBJECT && op != Opcode.SPUT_OBJECT) break;
                Reference ref = ((ReferenceInstruction) ins).getReference();
                if (op == Opcode.SGET_OBJECT && sameField(ref, plan.destination)) ref = plan.freeDestination;
                if (op == Opcode.SPUT_OBJECT && sameField(ref, plan.rowField)) ref = plan.newField;
                return new BuilderInstruction21c(op, ((OneRegisterInstruction) ins).getRegisterA(), ref);
            }
            case Format31i: {
                long literal = ((WideLiteralInstruction) ins).getWideLiteral();
                if (literal == plan.iconRes) literal = plan.secondIconRes;
                else if (literal == plan.titleRes) literal = plan.secondTitleRes;
                return new BuilderInstruction31i(op, ((OneRegisterInstruction) ins).getRegisterA(), (int) literal);
            }
            case Format11n:
                return new BuilderInstruction11n(op, ((OneRegisterInstruction) ins).getRegisterA(), ((NarrowLiteralInstruction) ins).getNarrowLiteral());
            case Format21s:
                return new BuilderInstruction21s(op, ((OneRegisterInstruction) ins).getRegisterA(), ((NarrowLiteralInstruction) ins).getNarrowLiteral());
            case Format11x:
                if (op != Opcode.MOVE_RESULT && op != Opcode.MOVE_RESULT_OBJECT) break;
                return new BuilderInstruction11x(op, ((OneRegisterInstruction) ins).getRegisterA());
            case Format35c: {
                FiveRegisterInstruction f = (FiveRegisterInstruction) ins;
                return new BuilderInstruction35c(op, f.getRegisterCount(), f.getRegisterC(), f.getRegisterD(), f.getRegisterE(),
                    f.getRegisterF(), f.getRegisterG(), ((ReferenceInstruction) ins).getReference());
            }
            case Format3rc: {
                RegisterRangeInstruction r = (RegisterRangeInstruction) ins;
                return new BuilderInstruction3rc(op, r.getStartRegister(), r.getRegisterCount(), ((ReferenceInstruction) ins).getReference());
            }
            default:
                break;
        }
        throw new Mismatch("settings row: the code that builds it has an instruction this tool does not copy (" + op.name + ")");
    }

    /**
     * Every place that adds the first row to a list, `sget-object vA, ROW` then `invoke-interface {vL, vA},
     * List.add(Object)`: the null check in front of the read is removed, and the second row is added
     * right after. Returns how many null checks were removed when `write` is set, otherwise how many
     * places add the row. A read that is not followed by an add is left as it is.
     */
    static int editListing(MutableMethodImplementation mut, Plan plan, boolean write) {
        List<BuilderInstruction> list = mut.getInstructions();
        List<Integer> reads = fieldReads(list, plan.rowField);
        int places = 0;
        int guards = 0;
        for (int n = reads.size() - 1; n >= 0; n--) {
            int index = reads.get(n);
            if (index + 1 >= list.size()) continue;
            BuilderInstruction add = list.get(index + 1);
            int reg = ((OneRegisterInstruction) list.get(index)).getRegisterA();
            if (!isListAdd(add, reg)) continue;
            places++;
            // `if-eqz vX, :skip` right before the read guards the row; without it the row is always listed.
            if (index > 0 && list.get(index - 1).getOpcode() == Opcode.IF_EQZ) {
                mut.replaceInstruction(index - 1, new BuilderInstruction10x(Opcode.NOP));
                guards++;
            }
            int at = index + 2;
            if (at < list.size() && (list.get(at).getOpcode() == Opcode.MOVE_RESULT)) at++;
            FiveRegisterInstruction call = (FiveRegisterInstruction) add;
            mut.addInstruction(at, new BuilderInstruction21c(Opcode.SGET_OBJECT, reg, plan.newField));
            mut.addInstruction(at + 1, new BuilderInstruction35c(Opcode.INVOKE_INTERFACE, 2, call.getRegisterC(), reg, 0, 0, 0,
                ((ReferenceInstruction) add).getReference()));
        }
        return write ? guards : places;
    }

    static boolean isListAdd(Instruction ins, int reg) {
        if (ins.getOpcode() != Opcode.INVOKE_INTERFACE) return false;
        FiveRegisterInstruction call = (FiveRegisterInstruction) ins;
        MethodReference ref = (MethodReference) ((ReferenceInstruction) ins).getReference();
        return call.getRegisterCount() == 2 && call.getRegisterD() == reg
            && ref.getDefiningClass().equals("Ljava/util/List;") && ref.getName().equals("add")
            && ref.getParameterTypes().size() == 1 && ref.getParameterTypes().get(0).equals("Ljava/lang/Object;")
            && ref.getReturnType().equals("Z");
    }

    /**
     * The click handler: the cases that load the class of InternalActivity now load the updater's. Before
     * the handler looks at the ordinal of the destination, the unused constant is sent to the second
     * activity by the same path, the `goto` that every case ends with:
     *
     *     check-cast vE, Destination
     *     sget-object vT, Destination.UNUSED         <- new
     *     if-ne vE, vT, :next                        <- new
     *     const-class vK, SecondActivity             <- new
     *     goto/32 :tail                              <- new
     *     :next
     *     invoke-virtual {vE}, Destination.ordinal()
     *     move-result vT
     */
    static void editHandler(MutableMethodImplementation mut, Plan plan) {
        List<BuilderInstruction> list = mut.getInstructions();
        List<Integer> sites = constClassSites(list, plan.oldActivity);
        if (sites.isEmpty()) throw new Mismatch("settings row: the handler that starts " + plan.oldActivity + " was not found");
        int site = sites.get(0);
        int classReg = ((OneRegisterInstruction) list.get(site)).getRegisterA();
        BuilderInstruction jump = site + 1 < list.size() ? list.get(site + 1) : null;
        if (jump == null || !(jump instanceof BuilderOffsetInstruction)
                || (jump.getOpcode() != Opcode.GOTO && jump.getOpcode() != Opcode.GOTO_16 && jump.getOpcode() != Opcode.GOTO_32)) {
            throw new Mismatch("second row: the case for " + plan.oldActivity + " does not end with a goto");
        }
        Label tail = ((BuilderOffsetInstruction) jump).getTarget();
        for (int index : sites) {
            BuilderInstruction old = list.get(index);
            mut.replaceInstruction(index, new BuilderInstruction21c(Opcode.CONST_CLASS, ((OneRegisterInstruction) old).getRegisterA(), new ImmutableTypeReference(plan.activity)));
        }

        int found = -1;
        for (int i = 0; i + 2 < list.size(); i++) {
            BuilderInstruction cast = list.get(i);
            if (cast.getOpcode() != Opcode.CHECK_CAST
                    || !((TypeReference) ((ReferenceInstruction) cast).getReference()).getType().equals(plan.enumType)) continue;
            int enumReg = ((OneRegisterInstruction) cast).getRegisterA();
            BuilderInstruction call = list.get(i + 1);
            BuilderInstruction result = list.get(i + 2);
            if (call.getOpcode() != Opcode.INVOKE_VIRTUAL || result.getOpcode() != Opcode.MOVE_RESULT) continue;
            MethodReference ref = (MethodReference) ((ReferenceInstruction) call).getReference();
            FiveRegisterInstruction five = (FiveRegisterInstruction) call;
            if (!ref.getName().equals("ordinal") || !ref.getParameterTypes().isEmpty() || !ref.getReturnType().equals("I")
                    || !(ref.getDefiningClass().equals(plan.enumType) || ref.getDefiningClass().equals("Ljava/lang/Enum;"))
                    || five.getRegisterCount() != 1 || five.getRegisterC() != enumReg) continue;
            if (((OneRegisterInstruction) result).getRegisterA() == enumReg) continue;
            if (found >= 0) throw new Mismatch("second row: more than one place reads the ordinal of a destination");
            found = i;
        }
        if (found < 0) throw new Mismatch("second row: the handler does not read the ordinal of the destination as expected");
        int enumReg = ((OneRegisterInstruction) list.get(found)).getRegisterA();
        int temp = ((OneRegisterInstruction) list.get(found + 2)).getRegisterA();
        if (!list.get(found + 1).getLocation().getLabels().isEmpty()) {
            throw new Mismatch("second row: something jumps to the ordinal of the destination");
        }
        if (enumReg > 15 || temp > 15) throw new Mismatch("second row: the registers of the handler do not fit the instruction");
        Label next = mut.newLabelForIndex(found + 1);
        int at = found + 1;
        mut.addInstruction(at++, new BuilderInstruction21c(Opcode.SGET_OBJECT, temp, plan.freeDestination));
        mut.addInstruction(at++, new BuilderInstruction22t(Opcode.IF_NE, enumReg, temp, next));
        mut.addInstruction(at++, new BuilderInstruction21c(Opcode.CONST_CLASS, classReg, new ImmutableTypeReference(plan.secondActivity)));
        mut.addInstruction(at, new BuilderInstruction30t(Opcode.GOTO_32, tail));
    }

    // ---- writing ---------------------------------------------------------------------------------------

    static Method withImplementation(Method m, MethodImplementation impl) {
        return new ImmutableMethod(m.getDefiningClass(), m.getName(), m.getParameters(), m.getReturnType(),
            m.getAccessFlags(), m.getAnnotations(), m.getHiddenApiRestrictions(), impl);
    }

    static ClassDef withMembers(ClassDef c, Iterable<? extends Field> fields, List<Method> methods) {
        return new ImmutableClassDef(c.getType(), c.getAccessFlags(), c.getSuperclass(), c.getInterfaces(),
            c.getSourceFile(), c.getAnnotations(), fields, methods);
    }

    /** Reloads a written DEX and decodes every instruction of the changed classes, so a malformed file fails the build. */
    static void verifyOutput(File written, Set<String> expectedTypes) {
        try {
            DexBackedDexFile d = DexFileFactory.loadDexFile(written, Opcodes.getDefault());
            Set<String> present = new HashSet<>();
            for (ClassDef c : d.getClasses()) {
                boolean check = expectedTypes.contains(c.getType());
                if (check) present.add(c.getType());
                for (Method m : c.getMethods()) {
                    MethodImplementation impl = m.getImplementation();
                    if (impl == null || !check) continue;
                    for (Instruction ins : impl.getInstructions()) {
                        if (ins instanceof ReferenceInstruction) ((ReferenceInstruction) ins).getReference().validateReference();
                    }
                }
            }
            if (!present.containsAll(expectedTypes)) throw new IllegalStateException("classes missing from output: " + expectedTypes);
        } catch (Exception e) {
            System.err.println("output " + written.getName() + " failed verification: " + e);
            System.exit(4);
        }
    }

    static String json(List<String> l) {
        StringBuilder s = new StringBuilder("[");
        for (int i = 0; i < l.size(); i++) {
            if (i > 0) s.append(",");
            s.append("\"").append(l.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append("\"");
        }
        return s.append("]").toString();
    }
}
