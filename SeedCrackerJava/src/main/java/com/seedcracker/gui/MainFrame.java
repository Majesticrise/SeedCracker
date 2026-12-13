package com.seedcracker.gui;

import com.seedcracker.core.*;

import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.border.TitledBorder;
import javax.swing.table.DefaultTableModel;
import javax.swing.table.JTableHeader;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainFrame extends JFrame {
    private static final Font FONT_UI = new Font(Font.SANS_SERIF, Font.PLAIN, 13);
    private static final Font FONT_UI_BOLD = new Font(Font.SANS_SERIF, Font.BOLD, 13);
    private static final Font FONT_MONO = new Font(Font.MONOSPACED, Font.PLAIN, 13);
    private static final Font FONT_MONO_SMALL = new Font(Font.MONOSPACED, Font.PLAIN, 12);
    private static final Color COLOR_ACCENT = new Color(0x2D, 0x5F, 0x8A);
    private static final Color COLOR_WARN = new Color(0xB0, 0x3A, 0x2B);
    private static final Color COLOR_GRID = new Color(0xDD, 0xDD, 0xDD);
    private static final Color COLOR_HEADER_BG = new Color(0xEC, 0xF1, 0xF6);

    private final JTextArea jsonArea = new JTextArea();
    private final DefaultTableModel seedModel = model("有符号值", "无符号值", "来源", "类型");
    private final DefaultTableModel structureModel = model("类型", "区块 X", "区块 Z", "来源");
    private final DefaultTableModel resultModel = model("世界种子", "结构种子");
    private final JTextArea statusArea = new JTextArea();
    private final JProgressBar progress = new JProgressBar();
    private final JButton cancelButton = new JButton("取消搜索");
    private final AtomicBoolean progressPending = new AtomicBoolean(false);
    private SearchSession activeSession = SearchSession.none();
    private SwingWorker<?, ?> activeWorker;
    private CapturedWorld captured;
    private Long worldFolderHashedSeed;
    private Long worldFolderWorldSeed;

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
                // 保持默认外观也可以正常运行。
            }
            UIManager.put("Button.font", FONT_UI);
            UIManager.put("Label.font", FONT_UI);
            UIManager.put("CheckBox.font", FONT_UI);
            UIManager.put("TabbedPane.font", FONT_UI);
            UIManager.put("Table.font", FONT_UI);
            UIManager.put("TableHeader.font", FONT_UI_BOLD);
            new MainFrame().setVisible(true);
        });
    }

    public MainFrame() {
        super("种子破解器（Java）");
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1200, 760);
        setMinimumSize(new Dimension(980, 620));
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(FONT_UI);
        tabs.addTab("世界文件夹", worldPanel());
        tabs.setToolTipTextAt(0, "打开世界文件夹，扫描 MCA，校验种子或执行 lifting 破解");
        tabs.addTab("捕捉数据（高级）", capturePanel());
        tabs.setToolTipTextAt(1, "加载捕捉 JSON、结构报告 JSON，查看种子条目");
        tabs.addTab("结构观测", structurePanel());
        tabs.setToolTipTextAt(2, "查看用于 lifting 的结构观测，执行求解");
        tabs.addTab("破解结果", resultPanel());
        tabs.setToolTipTextAt(3, "查看并保存世界种子候选");
        add(tabs, BorderLayout.CENTER);
        add(statusPanel(), BorderLayout.SOUTH);
    }

    private JPanel worldPanel() {
        JPanel panel = new JPanel(new BorderLayout(10, 10));
        panel.setBorder(new EmptyBorder(8, 8, 8, 8));

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JButton open = button("打开世界文件夹…", "选择 Minecraft Java 版世界文件夹", true);
        open.addActionListener(e -> openWorldFolder());
        top.add(open);
        panel.add(titledPanel("步骤 1：选择世界", top), BorderLayout.NORTH);

        JTextArea info = worldInfoArea;
        info.setEditable(false);
        info.setFont(FONT_MONO);
        info.setMargin(new Insets(8, 10, 8, 10));
        panel.add(titledPanel("世界信息 / 扫描结果", scroll(info)), BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JButton scan = button("扫描 MCA 并提取结构观测", "读取 region/*.mca 中的结构起点", false);
        scan.addActionListener(e -> scanWorldFolder());
        JButton check = button("校验种子 / 执行 lifting 破解", "校验已知种子，或直接求解 lifting", true);
        check.addActionListener(e -> runRecovery());
        JButton audit = button("核对写回质量", "检查 structures 写回的 References 与 BB 形状", false);
        audit.addActionListener(e -> auditWriteback());
        actions.add(scan);
        actions.add(check);
        actions.add(audit);
        ignoreWorldFolderSeedBox.setFont(FONT_UI);
        ignoreWorldFolderSeedBox.setForeground(COLOR_WARN);
        ignoreWorldFolderSeedBox.setToolTipText("调试：跳过 level.dat 种子的校验，把结构观测当未知种子直接 lifting 求解；恢复正确世界种子仍需捕捉 JSON 的 hashed seed。");
        actions.add(ignoreWorldFolderSeedBox);
        panel.add(titledPanel("步骤 2：扫描 / 求解", actions), BorderLayout.SOUTH);
        return panel;
    }

    private final JTextArea worldInfoArea = new JTextArea(
            "请选择一个 Minecraft Java 版世界文件夹。\n\n" +
            "程序会依次尝试：\n" +
            "1. 读取 level.dat 中的 Data.RandomSeed（旧版）或 Data.WorldGenSettings.seed（1.17+ 现代格式）；\n" +
            "2. 若 level.dat 不可用，则读取世界目录或其父目录的 server.properties 中的 level-seed；\n" +
            "3. 自动计算 hashed seed；\n" +
            "4. 点击“扫描 MCA 并提取结构观测”后，读取 region/*.mca 中的已生成结构起点，导入当前支持 linear random_spread 的 lifting 结构观测页并喂给 lifting solver。\n\n" +
            "注意：若 level.dat 已有世界种子，lifting 主要用于验证结构种子；若要从结构继续恢复世界种子，需要同时提供 LOGIN_PACKET/RESPAWN_PACKET 的 hashed seed。\n" +
            "调试选项“忽略 level.dat 种子（直接 lifting 求解）”会跳过上述校验，把结构观测当未知种子直接 lifting 求解；要恢复正确世界种子仍需要捕捉 JSON 的 hashed seed。JSON 捕捉数据入口在“捕捉数据（高级）”标签页。", 12, 60);

    private JPanel capturePanel() {
        JPanel panel = new JPanel(new BorderLayout(10, 10));
        panel.setBorder(new EmptyBorder(8, 8, 8, 8));
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JButton load = button("加载 JSON", "从文件加载捕捉数据 JSON", false);
        JButton example = button("加载示例", "填入一段示例 JSON", false);
        JButton parse = button("解析 / 刷新", "解析当前 JSON 并刷新表格", false);
        JButton importReport = button("导入结构报告 JSON…", "导入代理 2.7.8 structures.json", true);
        load.addActionListener(e -> loadJson());
        example.addActionListener(e -> loadExample());
        parse.addActionListener(e -> parseJson());
        importReport.addActionListener(e -> importStructureReport());
        bar.add(load);
        bar.add(example);
        bar.add(parse);
        bar.add(importReport);
        panel.add(titledPanel("捕捉数据操作", bar), BorderLayout.NORTH);

        panel.add(titledPanel("种子条目", scroll(table(seedModel))), BorderLayout.CENTER);

        jsonArea.setFont(FONT_MONO_SMALL);
        jsonArea.setMargin(new Insets(6, 8, 6, 8));
        JScrollPane jsonScroll = scroll(jsonArea);
        jsonScroll.setPreferredSize(new Dimension(0, 210));
        panel.add(titledPanel("捕捉 JSON（可直接粘贴 LOGIN/RESPAWN hashed seed）", jsonScroll), BorderLayout.SOUTH);
        return panel;
    }

    private JPanel structurePanel() {
        JPanel panel = new JPanel(new BorderLayout(10, 10));
        panel.setBorder(new EmptyBorder(8, 8, 8, 8));
        panel.add(titledPanel("结构观测列表", scroll(table(structureModel))), BorderLayout.CENTER);

        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JButton lifting = button("求解 lifting 并恢复世界种子", "以当前结构观测执行 lifting 求解", true);
        lifting.addActionListener(e -> runRecovery());
        includeEstimatedBox.setFont(FONT_UI);
        includeEstimatedBox.setForeground(COLOR_WARN);
        includeEstimatedBox.setToolTipText("代理估算坐标默认排除；勾选后参与求解有风险。");
        bar.add(lifting);
        bar.add(includeEstimatedBox);
        panel.add(titledPanel("求解控制", bar), BorderLayout.SOUTH);
        return panel;
    }

    private final JCheckBox includeEstimatedBox = new JCheckBox("允许代理估算坐标参与求解（风险）", false);
    private final JCheckBox ignoreWorldFolderSeedBox = new JCheckBox("调试：忽略 level.dat 种子（直接 lifting 求解）", false);

    /** 是否把世界文件夹里的种子当已知种子校验；仅用于 runRecovery 的分支判定。 */
    static boolean useWorldFolderSeedForValidation(Long worldFolderSeed, boolean ignoreDebugOption) {
        return worldFolderSeed != null && !ignoreDebugOption;
    }

    private JPanel resultPanel() {
        JPanel panel = new JPanel(new BorderLayout(10, 10));
        panel.setBorder(new EmptyBorder(8, 8, 8, 8));
        panel.add(titledPanel("世界种子候选", scroll(table(resultModel))), BorderLayout.CENTER);

        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT));
        JButton save = button("保存结果为 JSON", "把当前候选保存为 JSON 文件", true);
        save.addActionListener(e -> saveResults());
        bar.add(save);
        panel.add(titledPanel("结果操作", bar), BorderLayout.SOUTH);
        return panel;
    }

    private JPanel statusPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 6));
        panel.setBorder(new EmptyBorder(6, 8, 8, 8));
        statusArea.setEditable(false);
        statusArea.setRows(4);
        statusArea.setFont(FONT_MONO_SMALL);
        statusArea.setLineWrap(true);
        statusArea.setWrapStyleWord(true);
        statusArea.setMargin(new Insets(6, 8, 6, 8));
        panel.add(titledPanel("状态 / 诊断", scroll(statusArea)), BorderLayout.CENTER);
        JPanel progressBar = new JPanel(new BorderLayout(8, 0));
        progress.setPreferredSize(new Dimension(0, 22));
        progress.setStringPainted(true);
        progressBar.add(progress, BorderLayout.CENTER);
        cancelButton.addActionListener(e -> cancelActiveSearch());
        cancelButton.setEnabled(false);
        cancelButton.setFont(FONT_UI);
        progressBar.add(cancelButton, BorderLayout.EAST);
        panel.add(titledPanel("搜索进度", progressBar), BorderLayout.SOUTH);
        return panel;
    }

    private Path currentWorldFolder;

    private void openWorldFolder() {
        JFileChooser chooser = new JFileChooser();
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        chooser.setDialogTitle("选择 Minecraft 世界文件夹");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path folder = chooser.getSelectedFile().toPath();

        try {
            WorldFolderReader.WorldInfo info = WorldFolderReader.read(folder);
            currentWorldFolder = folder;
            captured = CapturedWorld.empty(info.mcVersion());
            worldFolderHashedSeed = info.hashedSeed();
            worldFolderWorldSeed = info.worldSeed();
            worldInfoArea.setText(formatWorldInfo(info));
            refreshReadiness();
            if (info.worldSeed() == 0L) {
                status("已读取世界文件夹：" + info.folder()
                        + "。注意：level.dat seed=0 默认会按已知种子校验；若结构来自其它种子，请勾选“忽略 level.dat 种子（直接 lifting 求解）”跳过校验。");
            } else {
                status("已读取世界文件夹：" + info.folder());
            }
        } catch (IOException e) {
            status("读取世界文件夹失败：" + e.getMessage());
        }
    }

    private void beginSearch(String message) {
        progressPending.set(false);
        cancelButton.setEnabled(true);
        progress.setIndeterminate(true);
        progress.setMaximum(100);
        progress.setValue(0);
        progress.setStringPainted(true);
        progress.setString("");
        status(message);
    }

    private void endSearch() {
        activeWorker = null;
        cancelButton.setEnabled(false);
        progress.setIndeterminate(false);
        progress.setValue(0);
        progress.setString("");
    }

    private void cancelActiveSearch() {
        activeSession.cancel();
        status("已请求取消搜索，正在等待当前任务退出…");
    }

    private void scanWorldFolder() {
        Path folder = currentWorldFolder;
        if (folder == null) {
            status("请先打开世界文件夹。");
            return;
        }
        beginSearch("正在扫描 region/*.mca 中的结构起点…");
        SwingWorker<McaStructureScanner.ScanResult, Void> worker = new SwingWorker<McaStructureScanner.ScanResult, Void>() {
            @Override
            protected McaStructureScanner.ScanResult doInBackground() {
                try {
                    return McaStructureScanner.scan(folder);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }

            @Override
            protected void done() {
                endSearch();
                try {
                    McaStructureScanner.ScanResult result = get();
                    captured = CapturedWorlds.withStructures(captured, result.observations());
                    refreshStructures();
                    refreshReadiness();
                    StringBuilder scanText = new StringBuilder();
                    scanText.append("\n\nMCA 扫描：region 文件 ")
                            .append(result.regionFiles())
                            .append("，读取 chunk ").append(result.chunksRead())
                            .append("，发现结构起点 ").append(result.structuresFound())
                            .append("，去重后可用于 lifting 的观测 ").append(result.observations().size())
                            .append("，扫描耗时 ").append(result.elapsedMillis()).append(" ms。\n");
                    scanText.append("发现的结构类型：\n");
                    if (result.discoveredStructures().isEmpty()) {
                        scanText.append("  （无）\n");
                    } else {
                        result.discoveredStructures().forEach((id, count) -> {
                            McaStructureScanner.SupportStatus status = result.supportStatuses().get(id);
                            scanText.append("  ").append(id).append(" x").append(count)
                                    .append(statusLabel(status)).append('\n');
                        });
                    }
                    appendStructureBits(scanText, result.observations());
                    scanText.append("来源统计：vanilla 精确 ")
                            .append(result.originCounts().getOrDefault(StructureObservation.Origin.VANILLA_EXACT, 0))
                            .append(" 条，代理中心 ")
                            .append(result.originCounts().getOrDefault(StructureObservation.Origin.PROXY_CENTER, 0))
                            .append(" 条，代理估算 ")
                            .append(result.estimateCount())
                            .append(" 条（默认排除，可在结构观测页勾选放行），未知 ")
                            .append(result.originCounts().getOrDefault(StructureObservation.Origin.UNKNOWN, 0))
                            .append(" 条。\n");
                    scanText.append("说明：末地要塞、埋藏宝藏、矿洞、海洋神殿等可能存在于存档里，但它们不符合当前 uniform-structure lifting 模型，因此不会进入结构观测表。\n");
                    if (!result.notes().isEmpty()) scanText.append(String.join("\n", result.notes())).append('\n');
                    worldInfoArea.setText(worldInfoArea.getText() + scanText);
                    status("MCA 扫描完成：导入 " + result.observations().size() + " 条 lifting 结构观测；发现 "
                            + result.discoveredStructures().size() + " 类结构。");
                } catch (Exception e) {
                    status("MCA 扫描失败：" + rootMessage(e));
                }
            }
        };
        worker.execute();
        activeWorker = worker;
    }

    private static String statusLabel(McaStructureScanner.SupportStatus status) {
        if (status == null) return "  [当前 lifting 不支持]";
        return switch (status) {
            case SUPPORTED -> "  [可用于 lifting]";
            case TRIANGULAR -> "  [当前 lifting 不支持：triangular spread]";
            case PROBABILISTIC -> "  [当前 lifting 不支持：概率结构]";
            case CONCENTRIC_RINGS -> "  [当前 lifting 不支持：同心环 + 生物群系搜索]";
            case UNSUPPORTED -> "  [当前 lifting 不支持]";
        };
    }

    private static boolean isLiftingId(String id) {
        if (id == null) return false;
        return McaStructureScanner.supportStatus(id) == McaStructureScanner.SupportStatus.SUPPORTED;
    }

    private void appendStructureBits(StringBuilder text, List<StructureObservation> observations) {
        String version = capturedVersion();
        Map<StructureKind, Double> bits = LiftingSolver.declaredBitsByKind(observations, version);
        if (bits.isEmpty()) return;
        text.append("结构贡献 lifting bits：\n");
        bits.forEach((kind, value) -> text.append("  ")
                .append(kind.displayName()).append(" x")
                .append(countKind(observations, kind)).append(" = ")
                .append(String.format(Locale.ROOT, "%.2f", value)).append(" bits\n"));
        text.append("合计 ")
                .append(String.format(Locale.ROOT, "%.2f", LiftingSolver.declaredLiftingBits(observations, version)))
                .append(" bits。\n");
    }

    private static long countKind(List<StructureObservation> observations, StructureKind kind) {
        if (observations == null) return 0L;
        return observations.stream().filter(obs -> obs != null && obs.kind() == kind).count();
    }

    private void auditWriteback() {
        Path folder = currentWorldFolder;
        if (folder == null) {
            status("请先打开世界文件夹。");
            return;
        }
        beginSearch("正在核对 structures 写回质量…");
        SwingWorker<String, Void> worker = new SwingWorker<>() {
            @Override
            protected String doInBackground() {
                try {
                    return McaStructureScanner.audit(folder);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }

            @Override
            protected void done() {
                endSearch();
                try {
                    String report = get();
                    worldInfoArea.setText(worldInfoArea.getText() + "\n\n" + report);
                    status("写回质量核对完成（详见世界文件夹页）。");
                } catch (Exception e) {
                    status("写回质量核对失败：" + rootMessage(e));
                }
            }
        };
        worker.execute();
        activeWorker = worker;
    }

    private static String originLabel(StructureObservation.Origin origin) {
        return switch (origin == null ? StructureObservation.Origin.UNKNOWN : origin) {
            case VANILLA_EXACT -> "vanilla 精确";
            case PROXY_CENTER -> "代理中心（按契约可用）";
            case PROXY_ESTIMATE -> "代理估算（默认排除）";
            case UNKNOWN -> "未知";
        };
    }

    private String capturedVersion() {
        return captured == null ? "1.21.10" : captured.mcVersion();
    }

    private String formatWorldInfo(WorldFolderReader.WorldInfo info) {
        CapturedSeed seed = new CapturedSeed(info.worldSeed(), info.seedSource());
        return String.format(Locale.ROOT, """
                世界文件夹：%s
                世界名称：%s
                版本：%s

                世界种子来源：%s
                种子来源说明：%s
                世界种子（有符号）：%s
                世界种子（无符号）：%s
                种子类型：%s

                hashed seed（有符号）：%s
                hashed seed（无符号）：%s

                %s
                %s
                """,
                info.folder(),
                info.worldName(),
                info.mcVersion(),
                info.seedSource().displayName(),
                info.seedDetail(),
                seed.signedString(),
                seed.unsignedString(),
                seed.kind().displayName(),
                Long.toString(info.hashedSeed()),
                Long.toUnsignedString(info.hashedSeed()),
                "说明：世界种子本身不是“散列化种子”；上面的 hashed seed 才是网络包中下发的值。",
                info.worldSeed() == 0L
                        ? "【警告】本世界种子为 0，默认会把它当已知种子校验；若区块来自其它种子，请勾选“忽略 level.dat 种子（直接 lifting 求解）”跳过校验。要恢复正确世界种子仍需捕捉 JSON 的 hashed seed。"
                        : ""
        );
    }

    private void loadJson() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择捕捉数据 JSON");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            jsonArea.setText(Files.readString(chooser.getSelectedFile().toPath()));
            parseJson();
        } catch (IOException e) {
            status("文件加载失败：" + e.getMessage());
        }
    }

    private void loadExample() {
        jsonArea.setText("""
                {
                  "mc_version": "1.21.4",
                  "seeds": [{"value": "-12345", "source": "LOGIN_PACKET"}],
                  "bedrock_blocks": [],
                  "structures": [],
                  "pillar_seed": null
                }
                """);
        parseJson();
    }

    private void importStructureReport() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("导入代理 structures.json");
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try {
            String json = Files.readString(chooser.getSelectedFile().toPath());
            StructureReport report = StructureReport.fromJson(json);
            List<StructureObservation> observations = report.toObservations();
            if (captured == null) captured = CapturedWorld.empty("1.21.10");
            captured = CapturedWorlds.withStructures(captured, observations);
            currentWorldFolder = null;
            worldFolderHashedSeed = null;
            worldFolderWorldSeed = null;
            refreshStructures();
            refreshReadiness();
            long centerCount = observations.stream()
                    .filter(o -> o.origin() == StructureObservation.Origin.PROXY_CENTER).count();
            long estimateCount = observations.stream()
                    .filter(o -> o.origin() == StructureObservation.Origin.PROXY_ESTIMATE).count();
            jsonArea.setText(json);
            String statusText = "结构报告已导入：status=" + report.status()
                    + "，type_trust " + report.typeTrust().size()
                    + " 项，variant_trust " + report.variantTrust().size()
                    + " 项，中心 " + centerCount + " 条参与，估算 " + estimateCount + " 条默认排除。";
            if (!"complete".equals(report.status())) {
                statusText += "（报告未完成，估算坐标不可作为 center 使用）";
            }
            status(statusText);
        } catch (Exception e) {
            status("结构报告导入失败：" + rootMessage(e));
        }
    }

    private void parseJson() {
        try {
            captured = CapturedWorld.fromJson(jsonArea.getText());
            currentWorldFolder = null;
            worldFolderHashedSeed = null;
            worldFolderWorldSeed = null;
            refreshCapture();
            refreshStructures();
            refreshReadiness();
            status("已解析捕捉数据，版本：" + captured.mcVersion());
        } catch (Exception e) {
            status("解析失败：" + rootMessage(e));
        }
    }

    private void refreshCapture() {
        seedModel.setRowCount(0);
        if (captured.seeds() == null) return;
        for (CapturedWorld.CapturedSeedJson seed : captured.seeds()) {
            long value = seed.valueAsLong();
            CapturedSeed cs = new CapturedSeed(value, seed.source());
            SeedSource source = seed.source() == null ? SeedSource.UNKNOWN : seed.source();
            seedModel.addRow(new Object[]{
                    cs.signedString(),
                    cs.unsignedString(),
                    source.displayName(),
                    cs.kind().displayName()
            });
        }
    }

    private void refreshStructures() {
        structureModel.setRowCount(0);
        if (captured.structures() == null) return;
        for (CapturedWorld.StructureInput input : captured.structures()) {
            StructureKind kind = input == null || input.kind() == null ? null : input.kind();
            StructureObservation.Origin origin = input == null ? null : input.origin();
            structureModel.addRow(new Object[]{
                    kind == null ? "未知结构" : kind.displayName(),
                    input == null ? 0 : input.chunkX(),
                    input == null ? 0 : input.chunkZ(),
                    originLabel(origin)});
        }
    }

    private void refreshReadiness() {
        if (captured == null) return;
        CrackPipeline.SeedBits bits = CrackPipeline.computeBits(captured);
        StringBuilder text = new StringBuilder();
        text.append(String.format(Locale.ROOT,
                "声明的 lifting 位=%.2f，有效约束位=%.2f，低阶段可用位=%.2f，普通信息位=%.2f%n",
                bits.declaredLifting(), bits.effectiveLifting(), bits.lowStageLifting(), bits.regular()));
        text.append("口径：声明位用于信息量统计；有效约束位是 lifting 准入；低阶段可用位只决定低阶段加速；"
                + "普通信息位属于传统路径，彼此不是统一 AND。\n");
        String rulesetNote = StructureConfig.rulesetNote(captured.mcVersion());
        if (!rulesetNote.isEmpty()) text.append(rulesetNote).append('\n');
        for (CrackPath path : CrackPath.values()) {
            PathReadiness r = CrackPipeline.readiness(path, captured, bits, worldFolderHashedSeed);
            text.append(path.displayName()).append("：")
                    .append(r.ready() ? "就绪" : "等待中")
                    .append(" —— ")
                    .append(r.reason())
                    .append('\n');
        }
        statusArea.setText(text.toString());
    }

    private void runRecovery() {
        if (captured == null) {
            status("请先加载世界文件夹或捕捉数据。");
            return;
        }
        Long hashed = CrackPipeline.hashedSeedFrom(captured);
        if (hashed == null) hashed = worldFolderHashedSeed;
        if (hashed == null) {
            status("当前捕捉数据中没有散列种子；请先加载带 LOGIN_PACKET/RESPAWN_PACKET 的 JSON，或补充网络包捕获。");
            return;
        }

        boolean fromWorldFolder = useWorldFolderSeedForValidation(
                worldFolderWorldSeed, ignoreWorldFolderSeedBox.isSelected());
        List<StructureObservation> observations = CrackPipeline.toObservations(captured);
        final long finalHashed = hashed;
        final boolean finalFromWorldFolder = fromWorldFolder;
        final boolean hasMcaObservations = !observations.isEmpty();
        if (finalFromWorldFolder && hasMcaObservations) {
            PathReadiness lifting = CrackPipeline.readiness(CrackPath.LIFTING, captured,
                    CrackPipeline.computeBits(captured));
            if (!lifting.ready()) {
                status("MCA 观测不足以进行 lifting 破解：" + lifting.reason());
                return;
            }
        }
        beginSearch(fromWorldFolder
                ? (hasMcaObservations ? "已读取世界种子与 MCA 观测，正在校验并尝试 lifting…" : "已读取世界种子，正在校验 hashed seed…")
                : "正在求解 lifting 结构种子…");
        final int threads = 0; // let the solver normalize to available cores (capped at 32)
        final boolean includeEstimated = includeEstimatedBox.isSelected();
        final SearchSession session = new SearchSession();
        activeSession = session;
        session.listener(new SearchListener() {
            @Override
            public void onProgress(long scanned, long total) {
                if (progressPending.compareAndSet(false, true)) {
                    SwingUtilities.invokeLater(() -> {
                        progressPending.set(false);
                        renderProgress(scanned, total);
                    });
                }
            }

            @Override
            public void onFailure(Throwable error) {
                SwingUtilities.invokeLater(() -> status("搜索失败：" + rootMessage(error)));
            }
        });
        final String version = captured.mcVersion();

        SwingWorker<RecoveryOutcome, Void> worker = new SwingWorker<>() {
            @Override
            protected RecoveryOutcome doInBackground() {
                return doRecovery(
                        finalFromWorldFolder, hasMcaObservations, finalHashed,
                        observations, version, structureSeedOfWorld(), session, threads, includeEstimated);
            }

            @Override
            protected void done() {
                endSearch();
                progress.setIndeterminate(false);
                resultModel.setRowCount(0);
                try {
                    RecoveryOutcome outcome = get();
                    List<CrackPipeline.WorldSeedResult> results = outcome.results();
                    for (CrackPipeline.WorldSeedResult result : results) {
                        resultModel.addRow(new Object[]{
                                Long.toString(result.worldSeed()),
                                Long.toString(result.structureSeed())
                        });
                    }
                    LiftingSolver.DetailedSolveReport report = outcome.report();
                    if (finalFromWorldFolder) {
                        status(String.format(Locale.ROOT,
                                report == null
                                        ? "世界文件夹种子已载入，hash 校验完成：%s"
                                        : "世界种子与 MCA 观测校验完成：%s（lifting 候选 %d，耗时 %d ms，低阶段候选 %d，线程 %d）",
                                Long.toString(results.get(0).worldSeed()),
                                report == null ? 0 : report.candidates().size(),
                                report == null ? 0 : report.elapsedMillis(),
                                report == null ? 0 : report.lowCandidates(),
                                report == null ? 0 : report.threads()));
                    } else {
                        status(report == null
                                ? "恢复完成：共 " + results.size() + " 个世界种子候选。"
                                : String.format(Locale.ROOT,
                                        "恢复完成：共 %d 个世界种子候选；lifting 耗时 %d ms，低阶段候选 %d，线程 %d。",
                                        results.size(), report.elapsedMillis(), report.lowCandidates(),
                                        report.threads()));
                    }
                    renderDiagnostics(report);
                } catch (Exception e) {
                    status("恢复失败：" + rootMessage(e));
                }
            }
        };
        worker.execute();
        activeWorker = worker;
    }

    private void renderProgress(long scanned, long total) {
        progress.setIndeterminate(false);
        int pct = total <= 0 ? 0 : (int) Math.min(100L, scanned * 100L / total);
        progress.setValue(pct);
        progress.setString("高位候选 " + scanned + " / " + total + "（" + pct + "%）");
    }

    /** 分阶段诊断：低位筛选、高位并行吞吐、按约束淘汰量、约束画像。 */
    private void renderDiagnostics(LiftingSolver.DetailedSolveReport report) {
        if (report == null) return;
        StringBuilder text = new StringBuilder();
        text.append(String.format(Locale.ROOT, "低阶段筛选（自适应 %d 位）：可用位 %.2f，命中 %d 个候选低位，耗时 %d ms%n",
                report.lowBits(), report.lowStageBits(), report.lowCandidates(), report.lowStageMillis()));
        text.append("低阶段可用位不足不影响准入，只会退化为高位扫描。\n");
        long totalHigh = report.totalHighCandidates();
        long eta = report.estimatedRemainingMillis();
        text.append(String.format(Locale.ROOT,
                "高位并行：线程 %d，已扫 %d / %d（%d%%），吞吐 %.0f/s，%s%n",
                report.threads(), report.highCandidatesScanned(), totalHigh,
                totalHigh <= 0 ? 0 : report.highCandidatesScanned() * 100 / totalHigh,
                report.throughputPerSecond(),
                report.stoppedEarly() ? "已提前停止" : (eta < 0 ? "剩余时间未知" : "预计剩余 " + eta + " ms")));
        if (!report.rejectedByKind().isEmpty()) {
            text.append("约束淘汰（按槽位汇总）：");
            report.rejectedByKind().forEach((kind, count) ->
                    text.append(kind.displayName()).append(' ').append(count).append("  "));
            text.append('\n');
        }
        if (report.excludedEstimated() > 0) {
            text.append(String.format(Locale.ROOT, "已默认排除代理估算坐标观测 %d 条；勾选“允许代理估算坐标参与求解（风险）”后才会使用。%n",
                    report.excludedEstimated()));
        }
        if (!report.profiles().isEmpty()) {
            text.append("约束画像（selectivity 从高到低，前 5 条）：\n");
            int shown = 0;
            for (ConstraintProfile profile : report.profiles()) {
                if (shown++ >= 5) break;
                text.append(String.format(Locale.ROOT, "  %s selectivity=%.4f ns/check=%.2f %s%n",
                        profile.kind().displayName(), profile.selectivity(),
                        profile.nanosPerCheck(), profile.reliability()));
            }
        }
        text.append(String.format(Locale.ROOT, "候选：%d 个（上限 1000）%s%n",
                report.candidates().size(), report.cancelled() ? "，已被取消" : ""));
        statusArea.setText(statusArea.getText() + "\n" + text);
    }

    private RecoveryOutcome doRecovery(boolean fromWorldFolder, boolean hasMcaObservations,
                                       long hashed, List<StructureObservation> observations,
                                       String version, long worldStructureSeed,
                                       SearchSession session, int threads, boolean includeEstimated) {
        if (!fromWorldFolder) {
            LiftingSolver.LiftingSearchRequest req = new LiftingSolver.LiftingSearchRequest(
                    observations, version, null, null, null, threads, false, 1000, includeEstimated);
            LiftingSolver.DetailedSolveReport report = LiftingSolver.solveDetailed(req, session);
            if (report.candidates().isEmpty()) return new RecoveryOutcome(List.of(), report);
            return new RecoveryOutcome(
                    CrackPipeline.recoverWorldSeeds(report.candidates(), hashed), report);
        }

        long worldSeed = worldFolderWorldSeed;
        long structureSeed = worldSeed & HashedSeeds.MASK48;
        boolean hashMatches = hashed == HashedSeeds.toHash(worldSeed);
        if (!hashMatches) {
            throw new IllegalStateException("level.dat 世界种子的 hashed seed 与捕获到的 hashed seed 不一致；请检查版本/来源。");
        }
        LiftingSolver.DetailedSolveReport report = null;
        if (hasMcaObservations) {
            LiftingSolver.LiftingSearchRequest req = new LiftingSolver.LiftingSearchRequest(
                    observations, version, structureSeed, null, null, threads, true, 1000, includeEstimated);
            report = LiftingSolver.solveDetailed(req, session);
            if (report.candidates().isEmpty()) {
                throw new IllegalStateException("lifting 求解未得到结构种子候选；请检查 MCA 观测是否来自该世界。");
            }
            boolean structureMatches = report.candidates().stream()
                    .anyMatch(candidate -> (candidate & HashedSeeds.MASK48) == structureSeed);
            if (!structureMatches) {
                throw new IllegalStateException("MCA 结构观测求解出的结构种子与 level.dat 世界种子不一致；可能扫描了错误的世界或版本不匹配。");
            }
        }
        List<CrackPipeline.WorldSeedResult> direct =
                List.of(new CrackPipeline.WorldSeedResult(worldSeed, structureSeed));
        return new RecoveryOutcome(direct, report);
    }

    private long structureSeedOfWorld() {
        return worldFolderWorldSeed == null ? 0L : worldFolderWorldSeed & HashedSeeds.MASK48;
    }

    private record RecoveryOutcome(List<CrackPipeline.WorldSeedResult> results,
                                   LiftingSolver.DetailedSolveReport report) {}

    private void saveResults() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("保存破解结果 JSON");
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;

        StringBuilder json = new StringBuilder("[\n");
        for (int i = 0; i < resultModel.getRowCount(); i++) {
            json.append("  {\"world_seed\": \"").append(resultModel.getValueAt(i, 0))
                    .append("\", \"structure_seed\": \"").append(resultModel.getValueAt(i, 1)).append("\"}");
            json.append(i + 1 < resultModel.getRowCount() ? ",\n" : "\n");
        }
        json.append("]\n");

        try {
            Files.writeString(chooser.getSelectedFile().toPath(), json.toString());
            status("结果已保存。");
        } catch (IOException e) {
            status("结果保存失败：" + e.getMessage());
        }
    }

    private void status(String message) {
        statusArea.setText(message);
    }

    private static String rootMessage(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private static DefaultTableModel model(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }

    // ---------- UI helper ----------

    private static Border panelBorder(String title) {
        TitledBorder titled = BorderFactory.createTitledBorder(title);
        titled.setTitleFont(FONT_UI_BOLD);
        titled.setTitleColor(COLOR_ACCENT);
        return titled;
    }

    private static JPanel titledPanel(String title, JComponent content) {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(panelBorder(title));
        panel.add(content, BorderLayout.CENTER);
        return panel;
    }

    private static JButton button(String text, String tooltip, boolean primary) {
        JButton b = new JButton(text);
        b.setFont(primary ? FONT_UI_BOLD : FONT_UI);
        b.setToolTipText(tooltip);
        b.setMargin(new Insets(5, 12, 5, 12));
        if (primary) {
            b.setBackground(COLOR_ACCENT);
            b.setForeground(Color.WHITE);
            b.setOpaque(true);
            b.setBorderPainted(false);
            b.setFocusPainted(false);
        }
        return b;
    }

    private static JScrollPane scroll(JComponent c) {
        JScrollPane pane = new JScrollPane(c);
        pane.setBorder(BorderFactory.createEmptyBorder());
        pane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        return pane;
    }

    private static JTable table(DefaultTableModel model) {
        JTable table = new JTable(model);
        table.setFont(FONT_UI);
        table.setRowHeight(28);
        table.setGridColor(COLOR_GRID);
        table.setShowHorizontalLines(true);
        table.setShowVerticalLines(false);
        table.setSelectionBackground(new Color(0xD6, 0xE4, 0xF0));
        table.setSelectionForeground(Color.BLACK);
        JTableHeader header = table.getTableHeader();
        header.setFont(FONT_UI_BOLD);
        header.setBackground(COLOR_HEADER_BG);
        header.setReorderingAllowed(false);
        return table;
    }
}
