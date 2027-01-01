/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package io.github.xiaotong6666.meowscope.compiler.adapter;

import static org.jetbrains.org.objectweb.asm.Opcodes.*;

import java.nio.file.*;
import java.util.zip.ZipFile;
import org.jetbrains.org.objectweb.asm.*;
import org.jetbrains.org.objectweb.asm.tree.*;

/** Replaces the bundled IntelliJ atomic increment with the equivalent volatile-read/CAS loop. */
public final class AndroidAtomicAdapter {
    public static void main(String[] arguments) throws Exception {
        String owner = "org/jetbrains/kotlin/com/intellij/util/containers/Unsafe";
        ClassNode type = new ClassNode();
        try (ZipFile jar = new ZipFile(arguments[0]);
                var input = jar.getInputStream(jar.getEntry(owner + ".class"))) {
            new ClassReader(input.readAllBytes()).accept(type, 0);
        }
        int initializer = 0, implementation = 0;
        for (MethodNode method : type.methods) {
            if (method.name.equals("<clinit>")) {
                for (AbstractInsnNode instruction : method.instructions.toArray()) {
                    if (!(instruction instanceof LdcInsnNode literal) || !"getAndAddInt".equals(literal.cst)) continue;
                    AbstractInsnNode end = instruction;
                    while (end != null
                            && !(end instanceof FieldInsnNode field
                                    && field.getOpcode() == PUTSTATIC
                                    && field.owner.equals(owner)
                                    && field.name.equals("getAndAddInt"))) end = end.getNext();
                    if (end == null) throw new IllegalStateException("Unexpected IntelliJ atomic initializer");
                    AbstractInsnNode after = end.getNext();
                    while (instruction != after) {
                        AbstractInsnNode next = instruction.getNext();
                        method.instructions.remove(instruction);
                        instruction = next;
                    }
                    initializer++;
                }
            }
            if (!method.name.equals("getAndAddInt") || !method.desc.equals("(Ljava/lang/Object;JI)I")) continue;
            method.instructions.clear();
            method.tryCatchBlocks.clear();
            if (method.localVariables != null) method.localVariables.clear();
            method.visibleLocalVariableAnnotations = null;
            method.invisibleLocalVariableAnnotations = null;
            LabelNode retry = new LabelNode();
            method.instructions.add(retry);
            method.instructions.add(new VarInsnNode(ALOAD, 0));
            method.instructions.add(new VarInsnNode(LLOAD, 1));
            method.instructions.add(
                    new MethodInsnNode(INVOKESTATIC, owner, "getIntVolatile", "(Ljava/lang/Object;J)I", false));
            method.instructions.add(new VarInsnNode(ISTORE, 4));
            method.instructions.add(new VarInsnNode(ALOAD, 0));
            method.instructions.add(new VarInsnNode(LLOAD, 1));
            method.instructions.add(new VarInsnNode(ILOAD, 4));
            method.instructions.add(new VarInsnNode(ILOAD, 4));
            method.instructions.add(new VarInsnNode(ILOAD, 3));
            method.instructions.add(new InsnNode(IADD));
            method.instructions.add(
                    new MethodInsnNode(INVOKESTATIC, owner, "compareAndSwapInt", "(Ljava/lang/Object;JII)Z", false));
            method.instructions.add(new JumpInsnNode(IFEQ, retry));
            method.instructions.add(new VarInsnNode(ILOAD, 4));
            method.instructions.add(new InsnNode(IRETURN));
            implementation++;
        }
        long fields = type.fields.stream()
                .filter(field -> field.name.equals("getAndAddInt"))
                .count();
        if (initializer != 1 || implementation != 1 || fields != 1)
            throw new IllegalStateException("Pinned IntelliJ atomic contract changed");
        type.fields.removeIf(field -> field.name.equals("getAndAddInt"));
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        Path output = Path.of(arguments[1], owner + ".class");
        Files.createDirectories(output.getParent());
        Files.write(output, writer.toByteArray());
    }
}
