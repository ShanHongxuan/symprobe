# SymProbe

SymProbe 用**符号执行**在 Java 字节码中寻找会让程序崩溃或死循环的输入，并把探索到的行为写成 **JUnit 5 测试**。

- **给出具体输入**：每个报告都附带一次可以直接运行的调用，例如 `Numbers.bucket(-2147483648, 9)`。
- **报告前先验证**：每个输入都会在真实 JVM 上重放，返回值、异常类型和行号与预测一致才算确认。
- **说明结论的范围**：每个方法都会标明是否探索完了输入范围内的所有路径；没有探索完时列出原因。
- **不需要改代码**：输入可以是 `.java` 文件、源码目录、class 目录或 jar 包。

在 Apache Commons 的 10 个类上，SymProbe 生成了 1323 个测试，全部编译并运行通过；还发现 commons-lang3 3.17.0 的 `ArrayUtils.reverse` 存在整数下溢，行为与 Javadoc 不符。详见[实验评估](docs/evaluation.md)。

## 快速开始

需要 JDK 17 或更高版本（在 17 和 21 上测试过）。Z3 已随依赖打包，不需要单独安装。

```bash
./gradlew build                                      # 编译、测试，并生成可执行 jar
java -jar build/libs/symprobe.jar examples/demo      # 分析示例程序
```

输出节选：

```text
demo.Numbers.bucket(int, int)
  BUG   AssertionError at demo.Numbers.bucket:23
        input: Numbers.bucket(-2147483648, 9)
  4 paths, 4/4 branches, 3 tests, 0.5 s
  complete: every path within the input bounds was explored

demo.Packets.parse(byte[])
  BUG   ArrayIndexOutOfBoundsException at demo.Packets.parse:31
        input: Packets.parse(new byte[] {1, -7})
  BUG   InfiniteLoop at demo.Packets.parse:27
        input: Packets.parse(new byte[] {2, -2})
  95 paths, 11/11 branches, 8 tests, 4.0 s
  incomplete: 30 path(s) dropped, loop bound reached

14 method(s) analysed (13 completely), 0 skipped, 8 bug(s), 63 test(s)
```

`bucket` 的错误来自 `Math.abs(Integer.MIN_VALUE)` 仍是负数。`parse` 把长度字节当成有符号数，长度为 `-2` 时读取位置退回原处，于是永远循环。

## 使用方法

```text
symprobe [选项] INPUT...
```

`INPUT` 是 `.java` 文件、`.jar` 文件，或者包含源码或 class 文件的目录。可以同时给出多个。

| 选项 | 含义 | 默认值 |
| --- | --- | --- |
| `-m CLASS[#METHOD]` | 只分析指定的类或方法 | 全部 |
| `-t DIR` | 把 JUnit 5 测试写到该目录 | 不生成 |
| `--sarif FILE` | 把 bug 写成 SARIF 2.1.0 报告，供 IDE 或代码平台读取 | 不生成 |
| `-v` | 同时列出没有 bug 的测试用例 | 关 |
| `--nullable` | 数组参数也尝试 `null` | 关 |
| `--max-array N` | 数组参数的最大长度 | 5 |
| `--loop-bound N` | 一次方法调用中，同一条指令最多判断多少次符号条件 | 64 |
| `--max-paths N` | 每个方法最多探索的路径数 | 5000 |
| `--timeout SECONDS` | 每个方法的探索时间 | 20 |
| `--strategy S` | 搜索顺序：`COVERAGE`、`BFS` 或 `DFS` | `COVERAGE` |

退出码为 `0` 表示没有发现 bug，`1` 表示发现 bug，`2` 表示参数错误或输入无法编译，因此可以直接用在 CI 中。

常见用法：

```bash
alias symprobe='java -jar build/libs/symprobe.jar'

# 只看一个方法，并列出所有测试用例
symprobe examples/demo -m Numbers#isTriangle -v

# 分析 jar 包中的一个类，生成测试和 SARIF 报告
symprobe commons-lang3-3.17.0.jar -m ArrayUtils -t generated-tests --sarif bugs.sarif
```

### 哪些情况算 bug

| 情况 | 是否报告 |
| --- | --- |
| JVM 或 JDK 抛出的异常（除零、越界、空指针等）传出入口方法 | 是 |
| `assert` 失败，即 `AssertionError` | 是 |
| 死循环、无限递归（重放时 3 秒未结束或栈溢出） | 是；极慢但会结束的循环也可能被算作死循环 |
| 程序主动 `throw` 的其他异常，如 `IllegalArgumentException` | 否，视为有意拒绝输入 |

除了找崩溃，还可以用 `assert` 写出期望的性质，让 SymProbe 寻找反例。例如 [`Numbers.isTriangle`](examples/demo/Numbers.java) 用 `long` 重新计算一遍，从而暴露 `int` 加法溢出。

SymProbe 不了解方法的前置条件。公开方法收到越界下标而崩溃时也会报告，是否需要修改由使用者判断。

### 生成的测试

```java
/** Defect at demo.Numbers.bucket:23. */
@Tag("bug")
@Test
void bucket_throwsAssertionError_1() throws Exception {
    assertThrows(java.lang.AssertionError.class, () -> Numbers.bucket(-2147483648, 9));
}
```

测试记录的是代码**当前**的行为，所以生成后全部通过，可以用作重构前的回归测试。暴露 bug 的测试带有 `bug` 标签；修复 bug 后它们会失败，这时应改成正确的期望值。死循环和无限递归不生成测试。

运行这些测试需要打开断言（`-ea`）。Gradle 和 Maven 默认已经打开。

## 工作原理

```mermaid
flowchart LR
    A[源码 / class / jar] --> B[加载字节码<br>program]
    B --> C[符号执行<br>engine]
    C <--> D[Z3 求解<br>solver]
    C --> E[挑选路径<br>求出具体输入]
    E --> F[真实 JVM 重放<br>replay]
    F --> G[控制台 / JUnit / SARIF<br>report]
```

SymProbe 把方法参数当作未知数，逐条解释字节码。遇到取决于输入的分支时，两侧各成为一条路径，并记录相应的条件。路径结束后，由 Z3 求出满足这些条件的具体输入。整数用 32/64 位的位向量表示，因此溢出、移位和类型转换都与 Java 一致。

具体设计和取舍见[设计文档](docs/design.md)。

## 主要限制

- 参数只支持整数类型、`char`、`boolean` 以及它们的一维数组。有其他参数的方法会被跳过并列出。
- 实例方法只在无参构造器创建的新对象上调用。
- 不跟踪浮点数的值和字符串的内容。
- “complete” 只对限定范围内的输入成立，例如长度不超过 5 的数组。

完整说明见[适用范围与限制](docs/limitations.md)。

## 项目结构

```text
src/main/java/symprobe/
  Main.java, Analysis.java   命令行与总流程
  program/                   读取输入、编译源码、查询类和方法
  solver/                    位向量运算、路径条件、增量求解
  engine/                    符号状态、字节码解释器、JDK 模型、路径搜索
  replay/                    在单独的 JVM 进程中重放测试用例
  report/                    控制台、JUnit 和 SARIF 输出
src/test/java/symprobe/      自动化测试
examples/demo/               带有已知 bug 的示例程序
scripts/evaluate.sh          在 Apache Commons 上重现实验
docs/                        设计、评估与限制
```

## 测试

`./gradlew build` 会运行全部测试，编译时把警告当作错误。

| 测试类 | 检查内容 |
| --- | --- |
| `BitVectorsTest` | 位向量运算在边界值上与 Java 运算结果相同 |
| `SemanticsTest` | 各类字节码的预测与真实 JVM 的行为一致 |
| `DetectionTest` | 示例程序恰好报告已知的 bug；不完整的探索会如实说明 |
| `OutputTest` | 生成的 JUnit 测试能编译并通过；SARIF 内容、退出码和错误处理 |
