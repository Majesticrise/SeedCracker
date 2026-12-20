<div align="center">

# SeedCracker Java

A Java Swing seed-cracking GUI derived from the algorithms in SeedcrackerX and Nether Bedrock Cracker.

The source targets Java 21 bytecode (`maven.compiler.release=21`). Building with Java 21 or newer both work; this project has been verified locally with Java 25 and Maven 3.9.9.

</div>

## Status

This is a self-contained Java rewrite that currently implements:

- direct Minecraft world-folder loading (`level.dat` `Data.RandomSeed`, with `server.properties level-seed` fallback);
- automatic hashed-seed computation from the loaded world seed;
- source-based seed classification (`HASHED_SEED`, `RAW_WORLD_SEED`, `STRUCTURE_SEED_48`, etc.);
- Minecraft `WorldSeed.toHash` / `fromHash` (SHA-256 little-endian);
- 2^16 sister-world-seed recovery from a structure seed plus captured hashed seed;
- Java `Random` LCG and region-structure primitives;
- declared/effective lifting-bit accounting with path-specific readiness;
- adaptive low-stage lifting filter (17–22 bits by offset divisibility) plus inverse enumeration of the selected constraint's first draw;
- expected-structure-seed O(n) verification fast path;
- JSON capture import/export and a Swing GUI.

The original Rust workspace remains only as algorithm reference; this Java project is the active implementation.

## Build

With Java 21+ and Maven on `PATH`:

```bash
mvn test
mvn package
java -jar target/seed-cracker.jar
```

GitHub Actions builds and tests with Temurin JDK 21.

### Windows local build (verified)

Your Maven installation was found under IntelliJ IDEA, not on `PATH`. Your current `JAVA_HOME` is invalid for Maven, so use a temporary override in PowerShell:

```powershell
$env:JAVA_HOME = "D:\yx\java25"
$env:MAVEN_OPTS = "--enable-native-access=ALL-UNNAMED"
$maven = "D:\yx\IntelliJ IDEA Community Edition 2024.3.1.1\plugins\maven\lib\maven3\bin\mvn.cmd"

& $maven -B test
& $maven -B -DskipTests package
& "D:\yx\java25\bin\java.exe" -jar target\seed-cracker.jar
```

Or use the included helper script from `cmd.exe` / PowerShell:

```powershell
.\local-build.cmd test
.\local-build.cmd -DskipTests package
```

The jar has been verified locally: it is a runnable fat jar (`Main-Class: com.seedcracker.gui.MainFrame`).

## World folder input

The primary tab is `世界文件夹`. Choose a Java Edition world folder. The program reads, in order:

1. `level.dat` → `Data.RandomSeed`, `Data.LevelName`, `Data.Version.Name` (supports gzip/zlib/plain NBT);
2. `server.properties` → `level-seed` (parsed with Java seed rules: numeric first, String.hashCode fallback), `level-name`;
3. If neither contains a seed, the folder is rejected with a Chinese error message.

The loaded value is labeled `原始世界种子`. The program computes its hashed seed and displays both signed and unsigned decimal forms. The JSON tab remains as an advanced exchange format for packet-captured data.

```json
{
  "mc_version": "1.21.4",
  "seeds": [
    {"value": "-12345", "source": "LOGIN_PACKET"}
  ],
  "bedrock_blocks": [],
  "structures": [
    {"kind": "DESERT_PYRAMID", "chunk_x": 3, "chunk_z": 4}
  ],
  "pillar_seed": null
}
```

Seed `value` may be signed or unsigned decimal; it is stored as a raw 64-bit pattern. Login/respawn seeds are classified as hashed seeds.

## Algorithm口径

- `toHash(seed)` = SHA-256 of the 64-bit seed's little-endian bytes, first 8 bytes read little-endian.
- `fromHash(structureSeed, hashedSeed)` enumerates 2^16 upper-bit candidates only.
- LIFTING 口径分三类：声明位（含 outpost）、有效约束位（排除 outpost）、低阶段可用位（排除 outpost；仅对"非 2 幂且含因子 2^k"的 offset 计 2k bit）。有效约束位 40 才 gate lifting 路径；32 regular bits gate the traditional path；它们不是统一 `AND`。声明位用于信息量统计，有效约束位是 lifting 准入，低阶段可用位只决定加速能力：`effective >= 40` 才准入，`low-stage < 40` 不影响准入，只表示无法低阶段加速、会退化为高位扫描。
- 低阶段自适应宽度 = 17 + max(k)，钳制到 17–22 位；`effectiveMaxK = lowBits - 17 = min(max(k), 5)`，低位过滤、逆向枚举的模数/步长/工作量都按这个有效位数计算（k > 5 的自定义配置只检查低位候选真正能决定的 5 位）。k=0（奇数 offset 或 2 的幂 offset）时该类观测在低阶段保持中性。village/trail_ruins (offset 26) 每类贡献 2 bit，trial_chambers (22) 每类贡献 2 bit（k=1），igloo (24) 每类贡献 6 bit。若 offset 是 2 的幂，Java `nextInt(bound)` 走高位分支，低位提升不适用。
- 逆向枚举（lifting 高位阶段）：对每个低位候选 L（固定 `seed mod 2^lowBits`），不再枚举种子高位，而是枚举所选约束的第一次 `next(31)` 抽取值 `d1`。接受分支 `d1 ≡ ox (mod offset)` 且 `d1 ≡ rho (mod 2^e)`，步长 `step = lcm(offset, 2^e) = 2^max(k, e) * oddPart(offset)`（k > e 时即 offset），兼容条件 `rho ≡ ox (mod 2^min(k, e))`；拒绝分支（非 2 幂）枚举拒绝带 `[2^31 - (2^31 mod offset), 2^31)` 内满足 `d1 ≡ rho (mod 2^e)` 的 d1 并模拟拒绝链；2 的幂 offset 无拒绝，枚举 `[ox<<(31-log2 o), (ox+1)<<(31-log2 o))` 内满足同余的 d1。每个低位候选分配固定上界 `M = ceil((2^31 - rej)/step) + ceil(rej/2^e)`（2 的幂第二项为 0）个工作项，越界项跳过但计入进度；枚举基准约束按 M 最小选择。生成种子后再精确检查所选约束的 z 坐标与其余约束。
- 非 2 的幂 offset 的 `nextInt(bound)` 存在极窄拒绝采样带（如 24 约 8/2^31，即 <4e-9/次），低阶段过滤沿用与原 `%4` 路径同级别的近似：工程上接受该极小理论漏解概率，不宣称严格零漏解。逆向枚举本身对所选约束精确（含拒绝分支），只改变候选生成顺序：`stopAfterFirst` / `maxResults` 返回新扫描顺序下的前 N 个，完整扫描（`maxResults` 足够大）的候选集合不变。
- Pillager Outpost contributes to declared lifting bits but not regular bits or effective validation constraints.
