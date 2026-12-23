# 跨框架序列化基准记录（Zeze vs Protobuf vs FlatBuffers）

独立记录跨框架序列化对比的重点结论与复测对照；正式合入的框架性能结论仍以 [BENCHMARK.md](../BENCHMARK.md) 为准。

## 基线环境与说明

- 基线提交：`9545a8aa2`（2026-12-23）
- 环境：JDK 21.0.5（OpenJDK 64-Bit Server VM），`-Xms2g -Xmx2g`
- 依赖（仅 `jmhImplementation`）：`protobuf-java:4.30.2`、`flatbuffers-java:25.2.10`
- 口径：**首轮为 1-fork 快速基线**（`-f 1 -wi 2 -i 3 -w 250ms -r 250ms -prof gc`）。`B/op` 与 Wire 字节为确定值；`ns/op` 置信区间较宽，仅作趋势参考，正式优化前/后对比请用 3-fork 命令复测。

## 校验与复测命令

在 `ZezeJava/` 目录执行：

```powershell
# 校验版本、单 jar、精确长度预计算与跨框架往返校验和
.\gradlew.bat :ZezeJavaTest:verifyCodecBench

# 正式 3-fork 复测
$common = @('-PjmhFork=3', '-PjmhWi=5', '-PjmhI=8', '-PjmhW=1s', '-PjmhR=1s', '-PjmhExtraArgs=-prof gc')
.\gradlew.bat :ZezeJavaTest:jmh '-PjmhFilter=Benchmark\.codec\.MoveCodecBench\..*' '-PbenchTag=codec-move-3f' @common
.\gradlew.bat :ZezeJavaTest:jmh '-PjmhFilter=Benchmark\.codec\.SendBinaryCodecBench\..*' '-PbenchTag=codec-send-fixed-3f' @common
.\gradlew.bat :ZezeJavaTest:jmh '-PjmhFilter=Benchmark\.codec\.SendMixedCodecBench\..*' '-PbenchTag=codec-send-mixed-3f' @common
.\gradlew.bat :ZezeJavaTest:jmh '-PjmhFilter=Benchmark\.codec\.PlayerDataCodecBench\..*' '-PbenchTag=codec-playerdata-3f' @common

# 汇总为 Markdown（包含分配放大倍数 = B/op ÷ Wire B）
python ZezeJavaTest/scripts/summarize_codec_jmh.py `
  --wire-sizes ZezeJavaTest/bench-results/codec-wire-sizes.json `
  --output ZezeJavaTest/bench-results/codec-summary.md `
  ZezeJavaTest/bench-results/jmh-codec-move-3f.json `
  ZezeJavaTest/bench-results/jmh-codec-send-fixed-3f.json `
  ZezeJavaTest/bench-results/jmh-codec-send-mixed-3f.json `
  ZezeJavaTest/bench-results/jmh-codec-playerdata-3f.json
```

## 首轮基线重点（1-fork，2026-12-23）

### 1. Wire 体积（字节）

| 场景 | Zeze | Protobuf | FlatBuffers |
|---|---:|---:|---:|
| `Move` | 32 | 31 | 64 |
| `Send:100` | 126 | 120 | 184 |
| `Send:65536` | 65,564 | 65,558 | 65,616 |
| `Send:131072` | 131,100 | 131,094 | 131,152 |
| `PlayerData:SMALL` | **525** | 731 | 1,608 |
| `PlayerData:MEDIUM` | **6,669** | 9,674 | 20,472 |
| `PlayerData:LARGE` | **122,229** | 183,030 | 357,440 |

### 2. 关键场景对比

**小协议 `MoveCodecBench`**

| 方法 | ns/op | B/op | 放大倍数 |
|---|---:|---:|---:|
| `buildEncodeZezeData` | 170.7 | 120.0 | 3.75× |
| `buildEncodeZezeBean` | 203.2 | 144.0 | 4.50× |
| `buildEncodeProtobuf` | 209.1 | 152.0 | 4.90× |
| `buildEncodeFlatBuffersOwned` | 696.2 | 392.0 | 6.13× |
| `encodeZezeDataReused` | 24.37 | 0.0 | 0.00× |
| `buildEncodeFlatBuffersReused` | 33.25 | 0.0 | 0.00× |
| `encodeProtobufReused` | 35.00 | 40.0 | 1.29× |
| `decodeFlatBuffersReadOneField` | 2.86 | 0.0 | - |
| `decodeFlatBuffersReadAllFields` | 8.91 | 0.0 | - |
| `decodeFlatBuffersMaterialize` | 100.8 | 48.0 | - |
| `decodeZezeDataReadAll` | 141.7 | 72.0 | - |
| `decodeZezeBeanReadAll` | 183.6 | 96.0 | - |
| `decodeProtobufReadAll` | 191.8 | 200.0 | - |

**混合大/小包 `SendMixedCodecBench`（`_PRE_ALLOC_SIZE_` 问题焦点）**

| 分布 | 方法 | ns/op | B/op | 放大倍数 |
|---|---|---:|---:|---:|
| `OCCASIONAL_64KB_1_IN_1000` (均 191.4 B) | `encodeZezeDefault` | **7,210.9** | **65,707.6** | **343.23×** |
| `OCCASIONAL_64KB_1_IN_1000` | `encodeZezeExactCalc` | 64.86 | 233.4 | 1.22× |
| `OCCASIONAL_64KB_1_IN_1000` | `encodeProtobufCached` | 93.77 | 241.4 | 1.30× |
| `BURST_THEN_100B` (126 B) | `encodeZezeDefault` | **10,455.7** | **65,576.3** | **520.45×** |
| `BURST_THEN_100B` | `encodeZezeExactCalc` | 48.52 | 168.0 | 1.33× |
| `BURST_THEN_100B` | `encodeProtobufCached` | 53.42 | 176.0 | 1.47× |
| `FIXED_128KB` (131,100 B) | `encodeZezeDefault` | 42,215.4 | 327,737 | 2.50× |
| `FIXED_128KB` | `encodeZezeExactCalc` | 20,200.5 | 131,145 | 1.00× |
| `FIXED_128KB` | `encodeProtobufCached` | 28,209.8 | 131,153 | 1.00× |

**嵌套业务对象 `PlayerDataCodecBench` (`scale=LARGE`)**

| 方法 | ns/op | B/op | 放大倍数 |
|---|---:|---:|---:|
| `buildEncodeZezeData` | 690,542 | 722,426 | 5.91× |
| `buildEncodeProtobuf` | 809,932 | 1,329,822 | 7.27× |
| `buildEncodeFlatBuffersOwned` | 818,644 | 1,132,758 | 3.17× |
| `buildEncodeZezeBean` | 1,489,472 | 3,132,796 | 25.63× |
| `encodeZezeDataDefault` | 214,047 | 196,670 | 1.61× |
| `encodeZezeBeanDefault` | 277,512 | 220,743 | 1.81× |
| `encodeZezeDataExactCalc` | 297,508 | 122,280 | 1.00× |
| `encodeProtobufCached` | 161,845 | 183,093 | 1.00× |
| `decodeFlatBuffersReadAllFields` | 92,712.4 | 274.6 | - |
| `decodeFlatBuffersMaterialize` | 233,697 | 501,950 | - |
| `decodeZezeDataReadAll` | 317,920 | 697,304 | - |
| `decodeProtobufReadAll` | 797,625 | 1,971,005 | - |
| `decodeZezeBeanReadAll` | 1,263,727 | 2,912,298 | - |

### 3. 核心结论

1. **无需替换 Zeze 序列化框架**：消除预分配问题后，Zeze 在小协议 `Move`、二进制包装 `Send` 上不慢于 Protobuf，在嵌套业务对象 `PlayerData` 上体积小约 33%（`Data` 构建+编码与解码均优于 Protobuf）。
2. **首要瓶颈是静态 `_PRE_ALLOC_SIZE_`**：单次 64 KB 大包污染后，后续 100 B 小包分配放大 **343×~520×**；固定 128 KB 大包受 64 KB 截断影响导致 `2.5×~3.0×` 扩容复制。
3. **次要优化点**：`encodeZezeBeanDefault` 在嵌套 `PList2` 场景因 `for-each` 迭代器比 `Data` 多分配约 24 KB（`LARGE`），可改为无分配下标遍历；`BSend` 等含大 `Binary` 字段的对象可直接按载荷大小预分配。

## 后续优化与复测记录

| 日期 / 提交 | 改动简述 | `OCCASIONAL_64KB` B/op (放大) | `BURST_THEN_100B` B/op (放大) | `FIXED_128KB` B/op (放大) | `PlayerData:LARGE` `encodeBean` B/op | `Move` ns/op 回归 |
|---|---|---:|---:|---:|---:|---|
| 2026-12-23 / `9545a8aa2` | 基线（1-fork） | 65,707.6 (343.23×) | 65,576.3 (520.45×) | 327,737 (2.50×) | 220,743 | 基线 |
| 2026-12-23 / 工作区 | `Binary` 载荷剥离 + 单 `int` 轻量 Infinispan 自适应预分配（上限 1 MB）+ 去 64 KB 硬截断 | **233.4 (1.22×)** | **168.0 (1.33×)** | **131,144.8 (1.00×)** | **146,382.8 (1.20×)** | **无回归**（3-fork `buildEncodeData` 95.4 ns / `buildEncodeBean` 119.6 ns） |

> 注：本轮 `MoveCodecBench` 为 3-fork 正式复测（`jmh-codec-move-prealloc-3f.json`）；`SendMixedCodecBench`、`PlayerDataCodecBench` 为 1-fork 快速复测（`-wi 2 -i 3 -w 200ms -r 200ms -prof gc`），其中 `PlayerData:LARGE` `encodeZezeDataDefault` 同步降至 `122,278.8 B/op (1.00×)`、`204,412.7 ns/op`；`SendMixed` 的 `PERIODIC_64KB_1_IN_10` 为 `6,712.1 B/op (1.01×)`、`ALTERNATING_100B_64KB` 为 `32,888.3 B/op (1.00×)`。

### 普通 Bean 策略对比（`PreAllocPolicyBench`，不含 `Binary`，1-fork `-w 150ms -r 150ms -prof gc`）

| 分布 | 线程 | `policyA_Max64K` (旧) | `policyC_Adaptive` (本次) | `policyF_Fixed64` | `policyF_Fixed256` |
|---|---:|---:|---:|---:|---:|
| `STABLE_SMALL_32B` | 1t / 4t | 17.9 / 28.6 ns, 72 B | 19.6 / 37.9 ns, **72 B** | 21.2 / 36.9 ns, 104 B | 57.5 / 114.8 ns, 296 B |
| `OCCASIONAL_64KB_1_IN_1000` | 1t / 4t | 13,337 / 18,604 ns, 65,577 B | **56.2 / 86.9 ns, 235 B** | 34.4 / 51.0 ns, 170 B | 80.3 / 113.9 ns, 362 B |
| `ALTERNATING_32B_64KB` | 1t / 4t | 15,077 / 15,400 ns, 65,577 B | 20,220 / 16,465 ns, 73,773 B | 7,305 / 7,026 ns, 32,880 B | 7,763 / 7,310 ns, 33,072 B |
| `STABLE_LARGE_128KB` | 1t / 4t | 47,676 / 43,995 ns, 196,666 B | **27,261 / 31,419 ns, 131,113 B** | 29,275 / 28,476 ns, 131,193 B | 27,420 / 29,331 ns, 131,385 B |
