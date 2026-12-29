# 实验评估

本文回答三个问题：

1. 引擎的预测是否可靠？
2. 能否在真实的代码中发现问题？
3. 默认的搜索策略是否合适？

## 设置

对象是三个广泛使用的 Apache Commons 库，直接分析 Maven Central 上发布的 jar 包，没有做任何修改：commons-lang3 3.17.0、commons-math3 3.6.1 和 commons-codec 1.17.1。选择的 10 个类以整数、位运算和数组代码为主，属于 SymProbe 的适用范围。它们不是随机抽取的，结果不能代表任意 Java 代码。

每个方法的探索时间设为 5 秒，其余参数用默认值。环境为 WSL2（10 个逻辑处理器、11 GB 内存）和 OpenJDK 21。

重现实验：

```bash
scripts/evaluate.sh        # 约 5 分钟，结果写入 build/evaluation/
```

脚本除了运行 SymProbe，还会把生成的测试与原库一起编译并运行。由于有时间限制，不同机器上的数字会略有差别。

## 结果

| 类 | 分析方法数 | 完整探索 | 跳过 | bug | 生成测试 | 测试通过 | 用时 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `ArrayUtils` | 198 | 120 | 168 | 6 | 476 | 476 | 127 s |
| `BooleanUtils` | 18 | 14 | 28 | 0 | 29 | 29 | 2 s |
| `CharUtils` | 14 | 12 | 9 | 0 | 37 | 37 | 2 s |
| `Conversion` | 33 | 32 | 9 | 51 | 442 | 442 | 12 s |
| `NumberUtils` | 20 | 20 | 41 | 0 | 66 | 66 | 3 s |
| `ArithmeticUtils` | 22 | 8 | 3 | 0 | 102 | 102 | 77 s |
| `MathArrays` | 11 | 8 | 48 | 2 | 28 | 28 | 3 s |
| `BinaryCodec` | 8 | 4 | 3 | 0 | 14 | 14 | 23 s |
| `Hex` | 15 | 3 | 10 | 3 | 22 | 22 | 28 s |
| `MurmurHash3` | 20 | 20 | 2 | 30 | 107 | 107 | 6 s |
| **合计** | **359** | **241** | **321** | **92** | **1323** | **1323** | **283 s** |

“跳过”是指参数类型不支持，或者没有可用的无参构造器。“bug”按异常类型和代码位置去重，多个方法经过同一位置时只计一次。

### 预测的可靠性

全部用例的重放结果都与预测一致，没有出现 `MISMATCH`。1323 个测试全部编译并通过。

### 一个真实的缺陷

`ArrayUtils.reverse(array, startIndexInclusive, endIndexExclusive)` 的 Javadoc 对 `endIndexExclusive` 的说明是：

> Undervalue (&lt; start index) results in no change.

SymProbe 找到了违反这条说明的输入：

```text
org.apache.commons.lang3.ArrayUtils.reverse(int[], int, int)
  BUG   ArrayIndexOutOfBoundsException at org.apache.commons.lang3.ArrayUtils.reverse:6757
        input: ArrayUtils.reverse(new int[] {}, -1, -2147483648)
```

原因是下面的减法发生了下溢，`j` 变成了 `Integer.MAX_VALUE`：

```java
int j = Math.min(array.length, endIndexExclusive) - 1;
while (j > i) {
    tmp = array[j];
```

手工验证：对 `{1, 2, 3}` 调用时，`endIndexExclusive` 为 `-5` 不改变数组，符合说明；为 `Integer.MIN_VALUE` 则抛出异常。只有这一个取值会触发，随机测试很难碰到。

表中 `ArrayUtils` 的 6 个 bug 就是这个问题在 `boolean`、`byte`、`char`、`short`、`int`、`long` 六个重载中的表现。

### 其余的报告

其余 86 个报告没有逐一审查。看过的部分大多是**调用者违反约定**，例如：

- `MurmurHash3.hash32(new byte[] {}, 4, 0)`：声明的长度超过数组的实际长度。
- `MathArrays.copyOf(new int[] {}, -1)`：要求复制的长度为负数。
- `Conversion.intToBinary(0, 0, new boolean[] {}, 0, 1)`：目标数组放不下结果，Javadoc 已注明会抛出该异常。

这些输入确实会让方法崩溃，但不能算库的缺陷。SymProbe 不了解方法的前置条件，无法自动区分两者。应用于自己的代码时，可以在方法开头检查参数并抛出 `IllegalArgumentException`，这类报告就会消失。

`Conversion.shortToBinary` 的情况介于两者之间。`nBools` 为 `Integer.MIN_VALUE` 时，方法开头的参数检查因溢出而放行，紧接着的内部断言却失败。两处本应等价的条件在溢出时不一致，不过只有打开断言时才能看到。

### 没有完整探索的原因

- `Object.getClass`、lambda 等不支持的特性，主要出现在 `ArrayUtils`。
- 时间不足。`ArithmeticUtils` 的最大公约数、乘方等算法含有循环以及符号乘除法，路径多，位向量公式也难解。
- 个别求解器超时。

每种原因和放弃的路径数都会出现在对应方法的报告中。

## 搜索策略

在四个类上比较三种策略，每个方法 5 秒。表中是各方法已覆盖分支数之和。

| 类 | `COVERAGE` | `BFS` | `DFS` |
| --- | ---: | ---: | ---: |
| `NumberUtils` | 132 | 132 | 132 |
| `ArithmeticUtils` | 369 | 386 | 306 |
| `Hex` | 26 | 26 | 26 |
| `BinaryCodec` | 52 | 52 | 52 |

能探索完，或分支很快就全部走到的方法，与策略无关。差别只出现在 `ArithmeticUtils`：`DFS` 明显较差，`COVERAGE` 则略低于 `BFS`。这里每种策略只运行了一次，结果受时间限制影响，不足以判断后两者的优劣，但也**没有显示出 `COVERAGE` 优于 `BFS`**。需要时可以用 `--strategy` 切换。

## 结论的局限

- 只考察了适合本工具的类，没有与 Symbolic PathFinder、EvoSuite 等工具比较。
- 库中的缺陷总数未知，因此无法给出漏报率。
- 测试描述当前行为，全部通过说明引擎对 Java 语义的模拟正确，不说明库本身正确。
