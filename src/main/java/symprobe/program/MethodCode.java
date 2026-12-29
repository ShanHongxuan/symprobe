package symprobe.program;

import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;

/** A method body addressed by instruction index. Instances are unique per method. */
public final class MethodCode {

    private final ClassNode owner;
    private final MethodNode node;
    private final boolean application;
    private final AbstractInsnNode[] instructions;
    private final int[] lines;

    MethodCode(ClassNode owner, MethodNode node, boolean application) {
        this.owner = owner;
        this.node = node;
        this.application = application;
        this.instructions = node.instructions.toArray();
        this.lines = new int[instructions.length];
        int line = -1;
        for (int i = 0; i < instructions.length; i++) {
            if (instructions[i] instanceof LineNumberNode number) {
                line = number.line;
            }
            lines[i] = line;
        }
    }

    public ClassNode owner() {
        return owner;
    }

    public MethodNode node() {
        return node;
    }

    /** Whether the method belongs to the analysed application rather than to the JDK. */
    public boolean isApplication() {
        return application;
    }

    public boolean isStatic() {
        return has(Opcodes.ACC_STATIC);
    }

    public boolean isAbstract() {
        return has(Opcodes.ACC_ABSTRACT);
    }

    public boolean isNative() {
        return has(Opcodes.ACC_NATIVE);
    }

    private boolean has(int flag) {
        return (node.access & flag) != 0;
    }

    public AbstractInsnNode instruction(int index) {
        return instructions[index];
    }

    public int indexOf(LabelNode label) {
        return node.instructions.indexOf(label);
    }

    /** Source line of an instruction, or -1 if compiled without debug information. */
    public int line(int index) {
        return lines[index];
    }

    /** Line at which the outermost loop around an instruction starts, or -1 if there is no loop. */
    public int loopLine(int index) {
        int start = index + 1;
        for (int i = index; i < instructions.length; i++) {
            if (instructions[i] instanceof JumpInsnNode jump) {
                start = Math.min(start, indexOf(jump.label));
            }
        }
        if (start > index) {
            return -1;
        }
        while (instructions[start].getOpcode() < 0) {
            start++; // the line number follows the label
        }
        return lines[start];
    }

    /**
     * All outcomes of the conditional branches and switches in this method. The hidden
     * {@code $assertionsDisabled} test of {@code assert} is skipped since assertions are always on.
     */
    public List<BranchEdge> branchEdges() {
        List<BranchEdge> edges = new ArrayList<>();
        for (int i = 0; i < instructions.length; i++) {
            for (int outcome = 0; outcome < outcomes(i); outcome++) {
                edges.add(new BranchEdge(this, i, outcome));
            }
        }
        return edges;
    }

    private int outcomes(int index) {
        AbstractInsnNode insn = instructions[index];
        if (insn instanceof JumpInsnNode && insn.getOpcode() != Opcodes.GOTO) {
            return isAssertionSwitch(index) ? 0 : 2;
        } else if (insn instanceof TableSwitchInsnNode table) {
            return table.labels.size() + 1;
        } else if (insn instanceof LookupSwitchInsnNode lookup) {
            return lookup.labels.size() + 1;
        }
        return 0;
    }

    /** Whether the instruction tests the synthetic {@code $assertionsDisabled} field. */
    public boolean isAssertionSwitch(int index) {
        return index > 0 && instructions[index - 1] instanceof FieldInsnNode field
                && field.name.equals("$assertionsDisabled");
    }

    @Override
    public String toString() {
        return owner.name.replace('/', '.') + "#" + node.name + node.desc;
    }

    /** One outcome of a branching instruction. */
    public record BranchEdge(MethodCode method, int instruction, int outcome) {}
}
