import UIKit
import ReplayKit

/// 极简界面：填/确认车机地址，点系统按钮开始直播。
final class MainViewController: UIViewController {

    private let hostField = UITextField()
    private let statusLabel = UILabel()
    private var picker: RPSystemBroadcastPickerView?
    private var resSegment: UISegmentedControl?
    private var fpsSegment: UISegmentedControl?

    /// 与 UISegmentedControl 下标一一对应，0 表示不压缩
    private let resOptions: [Int] = [854, 1280, 1920, 0]
    private let fpsOptions: [Int] = [15, 24, 30, 60]

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "CarCast 发送端"
        view.backgroundColor = .systemGroupedBackground
        buildUI()
        loadSavedHost()
        loadQuality()
    }

    private func buildUI() {
        let scroll = UIScrollView()
        scroll.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(scroll)

        let stack = UIStackView()
        stack.axis = .vertical
        stack.spacing = 14
        stack.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(stack)

        NSLayoutConstraint.activate([
            scroll.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            scroll.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scroll.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scroll.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            stack.topAnchor.constraint(equalTo: scroll.topAnchor, constant: 20),
            stack.leadingAnchor.constraint(equalTo: scroll.leadingAnchor, constant: 20),
            stack.trailingAnchor.constraint(equalTo: scroll.trailingAnchor, constant: -20),
            stack.bottomAnchor.constraint(equalTo: scroll.bottomAnchor, constant: -20)
        ])

        let tip = UILabel()
        tip.numberOfLines = 0
        tip.font = .systemFont(ofSize: 14)
        tip.textColor = .secondaryLabel
        tip.text = """
        使用步骤：
        1. 电脑/车机端打开接收端，记下屏幕上的 IP
        2. 手机和它在同一个 Wi-Fi
        3. 先点「测试连接」确认通，再点下面的系统面板选「开始直播」
        4. 从控制中心也能随时开始/停止

        注意：免费 Apple ID 自签时 App Group 不可用，
        上框里填的地址只有付费账号才会被扩展读到；
        自签版本请以"扩展实际会连的地址"那行为准。
        """
        stack.addArrangedSubview(tip)

        let hostLabel = UILabel()
        hostLabel.text = "车机地址"
        hostLabel.font = .boldSystemFont(ofSize: 15)
        stack.addArrangedSubview(hostLabel)

        hostField.borderStyle = .roundedRect
        hostField.placeholder = "例如 192.168.1.23"
        hostField.keyboardType = .numbersAndPunctuation
        hostField.autocapitalizationType = .none
        hostField.autocorrectionType = .no
        hostField.delegate = self
        stack.addArrangedSubview(hostField)

        let effective = UILabel()
        effective.numberOfLines = 0
        effective.font = .systemFont(ofSize: 12)
        effective.textColor = .secondaryLabel
        effective.text = "扩展实际会连：先自动发现（1.2 秒），找不到就用 "
            + "\(CastConfig.defaultHost):\(CastConfig.defaultPort)"
        stack.addArrangedSubview(effective)

        let resLabel = UILabel()
        resLabel.text = "分辨率"
        resLabel.font = .boldSystemFont(ofSize: 15)
        stack.addArrangedSubview(resLabel)

        let resSegment = UISegmentedControl(items: ["480P", "720P", "1080P", "原始"])
        resSegment.selectedSegmentIndex = 1
        resSegment.addTarget(self, action: #selector(qualityChanged), for: .valueChanged)
        self.resSegment = resSegment
        stack.addArrangedSubview(resSegment)

        let fpsLabel = UILabel()
        fpsLabel.text = "帧率"
        fpsLabel.font = .boldSystemFont(ofSize: 15)
        stack.addArrangedSubview(fpsLabel)

        let fpsSegment = UISegmentedControl(items: ["15", "24", "30", "60"])
        fpsSegment.selectedSegmentIndex = 2
        fpsSegment.addTarget(self, action: #selector(qualityChanged), for: .valueChanged)
        self.fpsSegment = fpsSegment
        stack.addArrangedSubview(fpsSegment)

        let qualityNote = UILabel()
        qualityNote.numberOfLines = 0
        qualityNote.font = .systemFont(ofSize: 12)
        qualityNote.textColor = .secondaryLabel
        qualityNote.text = "画质以车机端设置为准：车机连上后会告诉手机它能解多大，自动适配。\n"
            + "这里的选项只在付费开发者账号（有 App Group）时生效。"
        stack.addArrangedSubview(qualityNote)

        let picker = RPSystemBroadcastPickerView(frame: CGRect(x: 0, y: 0, width: 240, height: 56))
        picker.translatesAutoresizingMaskIntoConstraints = false
        picker.showsMicrophoneButton = false
        let bundleId = Bundle.main.bundleIdentifier ?? "com.carcast.sender"
        picker.preferredExtension = bundleId + ".BroadcastExtension"
        self.picker = picker
        stack.addArrangedSubview(picker)
        picker.heightAnchor.constraint(equalToConstant: 56).isActive = true
        picker.widthAnchor.constraint(equalToConstant: 240).isActive = true

        let startButton = UIButton(type: .system)
        startButton.setTitle("点这里选「开始直播」", for: .normal)
        startButton.titleLabel?.font = .systemFont(ofSize: 16, weight: .semibold)
        startButton.addTarget(self, action: #selector(startTapped), for: .touchUpInside)
        stack.addArrangedSubview(startButton)

        let testButton = UIButton(type: .system)
        testButton.setTitle("测试连接（先点这个）", for: .normal)
        testButton.titleLabel?.font = .systemFont(ofSize: 16, weight: .semibold)
        testButton.addTarget(self, action: #selector(testTapped), for: .touchUpInside)
        stack.addArrangedSubview(testButton)

        statusLabel.numberOfLines = 0
        statusLabel.font = .systemFont(ofSize: 13)
        statusLabel.textColor = .secondaryLabel
        statusLabel.text = "等待开始…"
        stack.addArrangedSubview(statusLabel)
    }

    private func loadSavedHost() {
        let config = CastConfig.loadHost()
        hostField.text = config.host
    }

    private func loadQuality() {
        let quality = CastConfig.loadQuality()
        if let index = resOptions.firstIndex(of: quality.maxDim) {
            resSegment?.selectedSegmentIndex = index
        } else {
            resSegment?.selectedSegmentIndex = 3
        }
        if let index = fpsOptions.firstIndex(of: quality.fps) {
            fpsSegment?.selectedSegmentIndex = index
        } else {
            fpsSegment?.selectedSegmentIndex = 2
        }
    }

    @objc private func qualityChanged() {
        let maxDim = resOptions[max(0, resSegment?.selectedSegmentIndex ?? 1)]
        let fps = fpsOptions[max(0, fpsSegment?.selectedSegmentIndex ?? 2)]
        CastConfig.saveQuality(maxDim: maxDim, fps: fps)
        let resText = maxDim == 0 ? "原始" : (maxDim >= 1920 ? "1080P" : (maxDim >= 1280 ? "720P" : "480P"))
        statusLabel.text = "已设为 \(resText) · \(fps) 帧（自签版本需用对应档位的包）"
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        // 让系统把"允许访问本地网络"的弹窗弹出来，扩展才有权限发包
        LanProbe.pokeLocalNetwork()
    }

    @objc private func testTapped() {
        view.endEditing(true)
        saveHost()
        var host = hostField.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if host.isEmpty {
            host = CastConfig.defaultHost
        }
        let target = host
        statusLabel.text = "正在测试 \(target):\(CastPacket.defaultPort) …"
        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let result = LanProbe.tcpTest(host: target, port: CastPacket.defaultPort)
            DispatchQueue.main.async {
                self?.statusLabel.text = result
            }
        }
    }

    @objc private func startTapped() {
        // 直接触发系统广播选择器（它是 RPSystemBroadcastPickerView 内部的按钮）
        guard let picker = picker else { return }
        for subview in picker.subviews {
            if let button = subview as? UIButton {
                button.sendActions(for: .allEvents)
                break
            }
        }
        saveHost()
    }

    private func saveHost() {
        let host = hostField.text?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !host.isEmpty {
            CastConfig.saveHost(host, port: Int(CastPacket.defaultPort))
            statusLabel.text = "已保存车机地址 \(host)"
        }
    }
}

extension MainViewController: UITextFieldDelegate {
    func textFieldShouldReturn(_ textField: UITextField) -> Bool {
        textField.resignFirstResponder()
        saveHost()
        return true
    }
}