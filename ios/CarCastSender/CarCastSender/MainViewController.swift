import UIKit
import ReplayKit

/// 极简界面：填/确认车机地址，点系统按钮开始直播。
final class MainViewController: UIViewController {

    private let hostField = UITextField()
    private let statusLabel = UILabel()
    private var picker: RPSystemBroadcastPickerView?

    override func viewDidLoad() {
        super.viewDidLoad()
        title = "CarCast 发送端"
        view.backgroundColor = .systemGroupedBackground
        buildUI()
        loadSavedHost()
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
        1. 车机端打开 CarCast 车机端，记下屏幕上的 IP
        2. 手机和车机连同一个 Wi-Fi
        3. 下面填好 IP，点「开始投屏」调起系统面板，再点「开始直播」
        4. 从控制中心也能随时开始/停止

        如果连不上，把 CastConfig.swift 里的 defaultHost 改成车机 IP 重新编译，最稳。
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