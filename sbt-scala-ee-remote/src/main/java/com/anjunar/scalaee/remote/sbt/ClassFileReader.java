package com.anjunar.scalaee.remote.sbt;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.constantpool.MethodHandleEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads a class file with the JDK's Class-File API. In Java, because the class-file reader of Scala 3.9 fails on cyclic
 * classes of the JDK behind {@code ClassModel.methods()}.
 */
final class ClassFileReader {

    private ClassFileReader() {}

    /** A member that code uses, {@code owner} as {@code java/lang/Class}; without a name only the class. */
    record Use(String owner, String name, int line) {}

    /** A field that is there once for the whole program. */
    record Shared(String name, String descriptor, boolean isFinal) {}

    record Result(String className, String source, List<Use> uses, List<Shared> shared) {}

    static Result read(byte[] bytes) {
        ClassModel model = ClassFile.of().parse(bytes);
        String source = model.findAttribute(Attributes.sourceFile()).map(a -> a.sourceFile().stringValue()).orElse("");

        List<Use> uses = new ArrayList<>();
        Map<String, String> answers = new HashMap<>();
        List<String> methods = new ArrayList<>();
        for (MethodModel method : model.methods()) {
            String type = method.methodType().stringValue();
            methods.add(method.methodName().stringValue());
            if (type.startsWith("()")) answers.put(method.methodName().stringValue(), type.substring(2));
            method.code().ifPresent(code -> {
                int line = 0;
                for (CodeElement e : code) {
                    switch (e) {
                        case LineNumber l -> line = l.line();
                        case InvokeInstruction i -> uses.add(new Use(i.owner().asInternalName(), i.name().stringValue(), line));
                        case FieldInstruction f -> uses.add(new Use(f.owner().asInternalName(), f.name().stringValue(), line));
                        case NewObjectInstruction n -> uses.add(new Use(n.className().asInternalName(), "", line));
                        case TypeCheckInstruction t -> uses.add(new Use(t.type().asInternalName(), "", line));
                        case ConstantInstruction.LoadConstantInstruction c when c.constantEntry() instanceof ClassEntry k ->
                            uses.add(new Use(k.asInternalName(), "", line));
                        case InvokeDynamicInstruction d -> {
                            for (LoadableConstantEntry a : d.invokedynamic().bootstrap().arguments())
                                if (a instanceof MethodHandleEntry h) {
                                    MemberRefEntry m = h.reference();
                                    uses.add(new Use(m.owner().asInternalName(), m.name().stringValue(), line));
                                }
                        }
                        default -> {}
                    }
                }
            });
        }

        // The fields of an `object` are static or belong to its only instance.
        boolean isObject = false;
        for (FieldModel field : model.fields())
            isObject |= field.fieldName().equalsString("MODULE$") && field.flags().has(AccessFlag.STATIC);
        List<Shared> shared = new ArrayList<>();
        for (FieldModel field : model.fields()) {
            String name = field.fieldName().stringValue();
            boolean isStatic = field.flags().has(AccessFlag.STATIC);
            if (name.equals("MODULE$") || field.flags().has(AccessFlag.SYNTHETIC) || !(isStatic || isObject)) continue;
            // A lazy val is written once, by the compiler's code; what it is, its accessor says.
            int lazy = name.indexOf("$lzy");
            if (name.startsWith("OFFSET$") || name.contains("bitmap$") || name.endsWith("$lzyHandle")) continue;
            if (lazy > 0) {
                String accessor = name.substring(0, lazy);
                if (answers.containsKey(accessor)) shared.add(new Shared(accessor, answers.get(accessor), true));
            } else {
                // A val of a trait is written once as well, by the trait: `shop$Prices$_setter_$limit_$eq`, where a var has `limit_$eq`.
                String setter = "$_setter_$" + name + "_$eq";
                boolean isFinal = field.flags().has(AccessFlag.FINAL) || methods.stream().anyMatch(method -> method.endsWith(setter));
                // What is private in a trait has the trait's name before its own.
                shared.add(new Shared(name.substring(name.lastIndexOf("$$") + 1).replaceFirst("^\\$", ""), field.fieldType().stringValue(), isFinal));
            }
        }
        return new Result(model.thisClass().asInternalName(), source, uses, shared);
    }
}
