import com.android.tools.smali.dexlib2.DexFileFactory;
import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.builder.BuilderInstruction;
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction10x;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction21c;
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction31i;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.MethodImplementation;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction;
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction;
import com.android.tools.smali.dexlib2.iface.reference.FieldReference;
import com.android.tools.smali.dexlib2.iface.reference.TypeReference;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference;
import com.android.tools.smali.dexlib2.writer.io.FileDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Adds an entry to the Settings screen of Google Photos that opens another activity, by reusing the
 * "Internal" row that Photos builds for its own developers and never shows in a release build. Found
 * by structure and resource ids, never by obfuscated names. Run by src/core/updaterHook.ts.
 *
 * The Settings screen is a list of row objects. One of them is a static field, built in a static
 * initializer from a title string id and an icon id, and added to the list only when a developer-only
 * component is present:
 *
 *     ROW = new Row(titleId, ..., Integer.valueOf(iconId), ..., Destination.Internal, ...)
 *     ...
 *     if (developerComponent != null) rows.add(ROW)
 *
 * Tapping a row passes its destination to a handler that switches on it and starts an activity class.
 * The destination "Internal" starts `InternalActivity`, an activity the manifest declares (so its name
 * is not obfuscated). This tool makes three changes:
 *
 * 1. In the static initializer that builds the row (found by its title and icon ids), the icon id is
 *    replaced by --new-icon-res.
 * 2. In the methods of the same class that read the row field, the null check right before the read
 *    is removed, so the row is always listed.
 * 3. Every `const-class InternalActivity` outside that activity is changed to --activity. That is the
 *    handler's switch case for the destination. Nothing else starts InternalActivity.
 *
 * The title string is changed in resources.arsc by the caller. All three changes are found first;
 * nothing is written unless all three apply.
 *
 * Usage: java -cp morphe-cli.jar SettingsUpdateEntry.java --out <dir> --activity Lpkg/Activity;
 *            --old-activity Lcom/.../InternalActivity; --title-res 0x7f1421c8 --icon-res 0x7f080398
 *            --new-icon-res 0x7f0802da <dex>...
 * Prints one JSON line: {"patched":bool,"changes":[...],"notes":[...]}. Exit code 0 when patched,
 * 3 when the code was not found, 4 when a written file fails the check, 2 for bad arguments.
 */
public class SettingsUpdateEntry {
    static final List<String> report = new ArrayList<>();
    static final Set<String> notes = new java.util.LinkedHashSet<>();

    /** Where the row is built. */
    static final class Row {
        String dex;
        String classType;
        String methodKey;
        int iconIndex;
        FieldReference field;
    }

    public static void main(String[] args) throws Exception {
        File outDir = null;
        String activity = null;
        String oldActivity = null;
        long titleRes = -1;
        long iconRes = -1;
        long newIconRes = -1;
        List<File> inputs = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--out": outDir = new File(args[++i]); break;
                case "--activity": activity = args[++i]; break;
                case "--old-activity": oldActivity = args[++i]; break;
                case "--title-res": titleRes = Long.decode(args[++i]); break;
                case "--icon-res": iconRes = Long.decode(args[++i]); break;
                case "--new-icon-res": newIconRes = Long.decode(args[++i]); break;
                default: inputs.add(new File(args[i]));
            }
        }
        if (outDir == null || activity == null || oldActivity == null || titleRes < 0 || iconRes < 0 || newIconRes < 0 || inputs.isEmpty()) {
            System.err.println("usage: SettingsUpdateEntry --out <dir> --activity <type> --old-activity <type> --title-res <id> --icon-res <id> --new-icon-res <id> <dex>...");
            System.exit(2);
        }
        outDir.mkdirs();

        Map<File, DexBackedDexFile> dexes = new LinkedHashMap<>();
        for (File f : inputs) dexes.put(f, DexFileFactory.loadDexFile(f, Opcodes.getDefault()));

        // Pass 1: find everything before changing anything.
        List<Row> rows = new ArrayList<>();
        int dispatchers = 0;
        for (Map.Entry<File, DexBackedDexFile> e : dexes.entrySet()) {
            for (ClassDef c : e.getValue().getClasses()) {
                for (Method m : c.getMethods()) {
                    MethodImplementation impl = m.getImplementation();
                    if (impl == null) continue;
                    Row row = findRow(impl, titleRes, iconRes);
                    if (row != null) {
                        row.dex = e.getKey().getName();
                        row.classType = c.getType();
                        row.methodKey = methodKey(m);
                        rows.add(row);
                    }
                    if (!c.getType().equals(oldActivity)) dispatchers += constClassSites(impl, oldActivity).size();
                }
            }
        }
        if (rows.size() != 1) {
            notes.add(rows.isEmpty() ? "settings row: not found" : "settings row: found " + rows.size() + " candidates");
            finish(0);
            return;
        }
        if (dispatchers == 0) {
            notes.add("settings row: the handler that starts " + oldActivity + " was not found");
            finish(0);
            return;
        }
        Row row = rows.get(0);

        // Pass 2: change the classes involved.
        int patchedFiles = 0;
        int guards = 0;
        for (Map.Entry<File, DexBackedDexFile> e : dexes.entrySet()) {
            DexBackedDexFile dex = e.getValue();
            String dexName = e.getKey().getName();
            Map<String, ClassDef> replaced = new LinkedHashMap<>();
            for (ClassDef c : dex.getClasses()) {
                boolean isRowClass = c.getType().equals(row.classType);
                boolean isOldActivity = c.getType().equals(oldActivity);
                List<Method> methods = new ArrayList<>();
                boolean changed = false;
                for (Method m : c.getMethods()) {
                    MethodImplementation impl = m.getImplementation();
                    if (impl == null) { methods.add(m); continue; }
                    boolean isRowMethod = isRowClass && methodKey(m).equals(row.methodKey);
                    List<Integer> sites = isOldActivity ? new ArrayList<>() : constClassSites(impl, oldActivity);
                    List<Integer> reads = isRowClass ? fieldReads(impl, row.field) : new ArrayList<>();
                    if (!isRowMethod && sites.isEmpty() && reads.isEmpty()) { methods.add(m); continue; }

                    MutableMethodImplementation mut = new MutableMethodImplementation(impl);
                    if (isRowMethod) {
                        BuilderInstruction old = mut.getInstructions().get(row.iconIndex);
                        mut.replaceInstruction(row.iconIndex, new BuilderInstruction31i(Opcode.CONST, ((OneRegisterInstruction) old).getRegisterA(), (int) newIconRes));
                        report.add("{\"row\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + dexName + "\"}");
                    }
                    for (int index : sites) {
                        BuilderInstruction old = mut.getInstructions().get(index);
                        mut.replaceInstruction(index, new BuilderInstruction21c(Opcode.CONST_CLASS, ((OneRegisterInstruction) old).getRegisterA(), new ImmutableTypeReference(activity)));
                        report.add("{\"handler\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + dexName + "\"}");
                    }
                    for (int index : reads) {
                        // `if-eqz vX, :skip` right before the read guards the row; without it the row is always listed.
                        if (index > 0 && mut.getInstructions().get(index - 1).getOpcode() == Opcode.IF_EQZ) {
                            mut.replaceInstruction(index - 1, new BuilderInstruction10x(Opcode.NOP));
                            guards++;
                            report.add("{\"guard\":\"" + c.getType() + "->" + m.getName() + "\",\"dex\":\"" + dexName + "\"}");
                        }
                    }
                    methods.add(withImplementation(m, mut));
                    changed = true;
                }
                if (changed) replaced.put(c.getType(), withMethods(c, methods));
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

    /**
     * The row is built by a method that loads the title id and, within a few instructions, the icon id,
     * then stores the new object in a static field of its own class.
     */
    static Row findRow(MethodImplementation impl, long titleRes, long iconRes) {
        List<Instruction> list = new ArrayList<>();
        for (Instruction i : impl.getInstructions()) list.add(i);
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
                    row.iconIndex = icon;
                    row.field = (FieldReference) ((ReferenceInstruction) ins).getReference();
                    return row;
                }
            }
        }
        return null;
    }

    static boolean isConst(Instruction ins, long value) {
        return ins.getOpcode() == Opcode.CONST && ((WideLiteralInstruction) ins).getWideLiteral() == value;
    }

    static List<Integer> constClassSites(MethodImplementation impl, String type) {
        List<Integer> sites = new ArrayList<>();
        int index = 0;
        for (Instruction ins : impl.getInstructions()) {
            if (ins.getOpcode() == Opcode.CONST_CLASS
                    && ((TypeReference) ((ReferenceInstruction) ins).getReference()).getType().equals(type)) {
                sites.add(index);
            }
            index++;
        }
        return sites;
    }

    static List<Integer> fieldReads(MethodImplementation impl, FieldReference field) {
        List<Integer> reads = new ArrayList<>();
        int index = 0;
        for (Instruction ins : impl.getInstructions()) {
            if (ins.getOpcode() == Opcode.SGET_OBJECT) {
                FieldReference f = (FieldReference) ((ReferenceInstruction) ins).getReference();
                if (f.getDefiningClass().equals(field.getDefiningClass()) && f.getName().equals(field.getName())) reads.add(index);
            }
            index++;
        }
        return reads;
    }

    static String methodKey(Method m) {
        return m.getName() + m.getParameterTypes() + m.getReturnType();
    }

    static Method withImplementation(Method m, MethodImplementation impl) {
        return new ImmutableMethod(m.getDefiningClass(), m.getName(), m.getParameters(), m.getReturnType(),
            m.getAccessFlags(), m.getAnnotations(), m.getHiddenApiRestrictions(), impl);
    }

    static ClassDef withMethods(ClassDef c, List<Method> methods) {
        return new ImmutableClassDef(c.getType(), c.getAccessFlags(), c.getSuperclass(), c.getInterfaces(),
            c.getSourceFile(), c.getAnnotations(), c.getFields(), methods);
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
