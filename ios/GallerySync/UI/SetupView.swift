import Photos
import SwiftUI

private let steps = 5

struct SetupView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.palette) private var pal

    var body: some View {
        VStack(spacing: 0) {
            if model.step > 0 {
                HStack(spacing: 12) {
                    Button { model.step -= 1 } label: {
                        Image(systemName: "chevron.left").font(.body.weight(.semibold))
                            .frame(width: 40, height: 40)
                            .liquidGlass(Circle(), interactive: true)
                    }
                    .buttonStyle(.plain)
                    Bar(value: Double(model.step) / Double(steps - 1), color: pal.accent, track: Color(.tertiarySystemFill), height: 6)
                    Text("\(model.step)/\(steps - 1)").font(.footnote).foregroundStyle(.secondary)
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 10)
            }
            switch model.step {
            case 1: PermissionStep()
            case 2: LoginStep()
            case 3: OptionsStep()
            case 4: FinishStep()
            default: WelcomeStep()
            }
        }
        .background(pal.background.ignoresSafeArea())
    }
}

/// One page of the wizard: icon, title, text, content, and a big button at the bottom.
private struct StepPage<Content: View>: View {
    @Environment(\.palette) private var pal
    let icon: String
    let title: String
    let subtitle: String
    let button: String
    var enabled = true
    var busy = false
    let onButton: () -> Void
    @ViewBuilder var content: Content

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Image(systemName: icon)
                        .font(.system(size: 30, weight: .semibold))
                        .foregroundStyle(pal.accent)
                        .frame(width: 64, height: 64)
                        .background(pal.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 20))
                        .padding(.top, 12)
                    Text(title).font(.title2.bold())
                    Text(subtitle).font(.body).foregroundStyle(.secondary)
                    content
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 16)
            }
            Button(action: onButton) {
                ZStack {
                    if busy { ProgressView().tint(pal.onAccent) } else { Text(button).font(.headline) }
                }
                .frame(maxWidth: .infinity, minHeight: 54)
                .foregroundStyle(enabled ? pal.onAccent : Color.secondary)
                .liquidGlass(Capsule(), tint: enabled ? pal.accent : nil, interactive: true)
            }
            .buttonStyle(.plain)
            .disabled(!enabled || busy)
            .padding(.horizontal, 24)
            .padding(.bottom, 16)
        }
    }
}

private struct InfoRow: View {
    @Environment(\.palette) private var pal
    let icon: String
    let title: String
    let text: String
    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: icon).foregroundStyle(pal.accent).frame(width: 28)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.subheadline.weight(.semibold))
                Text(text).font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, 4)
    }
}

private struct NumberedStep<Action: View>: View {
    @Environment(\.palette) private var pal
    let n: Int
    let done: Bool
    let title: String
    var text: String?
    @ViewBuilder var action: Action
    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            ZStack {
                Circle().fill(done ? Color.success : pal.accent.opacity(0.15))
                if done { Image(systemName: "checkmark").font(.caption.bold()).foregroundStyle(.white) }
                else { Text("\(n)").font(.footnote.bold()).foregroundStyle(pal.accent) }
            }
            .frame(width: 28, height: 28)
            VStack(alignment: .leading, spacing: 4) {
                Text(title).font(.body.weight(.medium))
                if let text { Text(text).font(.subheadline).foregroundStyle(.secondary) }
                action
            }
        }
        .padding(14)
    }
}

// MARK: steps

private struct WelcomeStep: View {
    @EnvironmentObject private var model: AppModel
    var body: some View {
        StepPage(icon: "icloud.and.arrow.up", title: "আপনার গ্যালারি, Telegram-এ নিরাপদে",
                 subtitle: "ফোনের প্রতিটা ছবি আর ভিডিও আপনার নিজের Telegram-এ জমা হবে, অ্যালবাম অনুযায়ী সাজানো।",
                 button: "শুরু করি", onButton: { model.step = 1 }) {
            InfoRow(icon: "person.3", title: "একটা প্রাইভেট \"Gallery\"", text: "অ্যাপ নিজেই তৈরি করবে, শুধু আপনি থাকবেন। অন্য কেউ দেখতে পারবে না।")
            InfoRow(icon: "rectangle.stack", title: "প্রতিটা অ্যালবামের আলাদা সেকশন", text: "Camera, WhatsApp, Screenshots… সব আলাদা আলাদা Topic-এ।")
            InfoRow(icon: "livephoto", title: "Live Photo হুবহু", text: "ছবি আর তার নড়াচড়ার অংশ দুটোই যায়, ফেরত আনলে আবার Live Photo হয়।")
            InfoRow(icon: "archivebox", title: "নিজে থেকেই Archive-এ", text: "চ্যাট লিস্ট পরিষ্কার থাকবে, দরকার হলে Archive থেকে খুলবেন।")
            InfoRow(icon: "film", title: "২ GB পর্যন্ত ভিডিও", text: "আপনার নিজের অ্যাকাউন্ট দিয়ে পাঠানো হয়, তাই বড় ভিডিওও যাবে।")
            Text("সেটআপ করতে ১ মিনিট লাগবে।").font(.subheadline).foregroundStyle(.secondary).padding(.top, 4)
        }
    }
}

private struct PermissionStep: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.scenePhase) private var phase
    @State private var status = Permissions.photoStatus
    @State private var notifications = false

    var body: some View {
        let full = status == .authorized
        let limited = status == .limited
        let denied = status == .denied || status == .restricted
        StepPage(icon: "photo.on.rectangle.angled", title: "ছবি দেখার অনুমতি",
                 subtitle: "অ্যালবাম আর ছবি খুঁজে পেতে অ্যাপের আপনার Photos পড়ার অনুমতি লাগবে। ছবি শুধু আপনার Telegram-এই যাবে।",
                 button: full || limited ? "পরের ধাপ" : (denied ? "সেটিংস খুলুন" : "অনুমতি দিন"),
                 onButton: {
                     if full || limited { model.step = 2 }
                     else if denied { openSystemSettings() }
                     else { Task { status = await Permissions.requestPhotos() } }
                 }) {
            CardBox {
                VStack(alignment: .leading, spacing: 0) {
                    NumberedStep(n: 1, done: full, title: "সব ছবি ও ভিডিও",
                                 text: full ? "অনুমতি দেওয়া হয়েছে" : "\"Allow Full Access\" বেছে নিন") { EmptyView() }
                    if limited {
                        Text("আপনি শুধু কিছু ছবি বেছে দিয়েছেন। সব অ্যালবাম ব্যাকআপ করতে Settings → Gallery Sync → Photos → \"Full Access\" দিন।")
                            .font(.subheadline).foregroundStyle(Color.warning).padding(.horizontal, 14).padding(.bottom, 10)
                    }
                    NumberedStep(n: 2, done: notifications, title: "নোটিফিকেশন",
                                 text: "ব্যাকআপ থেমে গেলে জানাবে") {
                        if !notifications {
                            Button("চালু করুন") { Task { notifications = await Permissions.requestNotifications() } }
                                .liquidGlassButton().padding(.top, 4)
                        }
                    }
                }
            }
            if denied {
                Text("অনুমতি পাওয়া যায়নি। নিচের বাটনে চাপ দিয়ে সেটিংস থেকে \"Photos → Full Access\" দিন।")
                    .font(.subheadline).foregroundStyle(.red)
            }
        }
        .task { notifications = await Permissions.notificationsAllowed() }
        .onChange(of: phase) { _, p in if p == .active { status = Permissions.photoStatus } }
    }
}

private struct LoginStep: View {
    @EnvironmentObject private var model: AppModel
    @ObservedObject private var tg = Tg.shared
    @State private var input = ""

    private struct Ui {
        let title: String
        let subtitle: String
        let label: String
        let button: String
        var keyboard: UIKeyboardType = .default
        var secure = false
    }

    var body: some View {
        switch tg.auth {
        case .ready:
            let p = model.prefs
            StepPage(icon: "checkmark.seal", title: "লগইন হয়েছে",
                     subtitle: "\(p.accountName.isEmpty ? "আপনার অ্যাকাউন্ট" : p.accountName) \(p.accountPhone.isEmpty ? "" : "(+\(p.accountPhone))")",
                     button: "পরের ধাপ", onButton: { model.step = 3 }) {
                Text("এই অ্যাকাউন্টেই Gallery তৈরি হবে আর ছবিগুলো যাবে।")
            }
        case .loading, .loggingOut, .problem:
            let problem: String? = { if case .problem(let m) = tg.auth { return m }; return nil }()
            StepPage(icon: problem == nil ? "hourglass" : "exclamationmark.triangle",
                     title: problem == nil ? "Telegram চালু হচ্ছে…" : "সমস্যা হয়েছে",
                     subtitle: problem ?? "এক মুহূর্ত…", button: "আবার চেষ্টা", enabled: problem != nil,
                     onButton: { model.changeNumber() }) {
                if problem == nil { ProgressView() }
            }
        default:
            let ui = ui(for: tg.auth)
            StepPage(icon: "paperplane", title: ui.title, subtitle: ui.subtitle, button: ui.button,
                     enabled: !input.trimmingCharacters(in: .whitespaces).isEmpty, busy: model.loginBusy,
                     onButton: submit) {
                Group {
                    if ui.secure {
                        SecureField(ui.label, text: $input)
                    } else {
                        TextField(ui.label, text: $input)
                            .keyboardType(ui.keyboard)
                            .textContentType(ui.keyboard == .numberPad ? .oneTimeCode : nil)
                            .autocorrectionDisabled()
                            .textInputAutocapitalization(.never)
                    }
                }
                .font(.title3)
                .padding(14)
                .background(Color(.tertiarySystemFill), in: RoundedRectangle(cornerRadius: 14))
                .onSubmit(submit)
                if let err = model.loginError {
                    Text(err).font(.subheadline).foregroundStyle(.red)
                }
                if tg.auth != .waitPhone {
                    HStack {
                        if case .waitCode = tg.auth { Button("আবার কোড পাঠান") { model.resendCode() } }
                        Spacer()
                        Button("নম্বর বদলান") { input = ""; model.changeNumber() }
                    }
                    .font(.subheadline)
                }
                Text("লগইন শুধু এই ফোনেই থাকে। অ্যাপ আপনার অ্যাকাউন্ট দিয়ে শুধু Gallery গ্রুপ তৈরি করে আর সেখানে ছবি পাঠায়, অন্য কিছু করে না।")
                    .font(.footnote).foregroundStyle(.secondary).padding(.top, 8)
            }
            .onChange(of: tg.auth) { _, _ in input = "" }
        }
    }

    private func ui(for a: Auth) -> Ui {
        switch a {
        case .waitCode(let phone, let inTelegram, _):
            return Ui(title: "কোড দিন",
                      subtitle: inTelegram ? "আপনার অন্য ডিভাইসের Telegram অ্যাপে \"Telegram\" নামের চ্যাটে একটা লগইন কোড এসেছে (\(phone))।"
                                           : "\(phone) নম্বরে SMS-এ একটা কোড পাঠানো হয়েছে।",
                      label: "লগইন কোড", button: "লগইন করুন", keyboard: .numberPad)
        case .waitPassword(let hint):
            return Ui(title: "২-ধাপের পাসওয়ার্ড",
                      subtitle: "আপনার অ্যাকাউন্টে Two-Step Verification চালু আছে। Telegram-এর ক্লাউড পাসওয়ার্ডটা দিন।" + (hint.isEmpty ? "" : " (ইঙ্গিত: \(hint))"),
                      label: "পাসওয়ার্ড", button: "লগইন করুন", secure: true)
        case .waitEmail:
            return Ui(title: "ইমেইল দিন", subtitle: "Telegram এই লগইনের জন্য একটা ইমেইল চাইছে।", label: "ইমেইল",
                      button: "পরের ধাপ", keyboard: .emailAddress)
        case .waitEmailCode(let pattern):
            return Ui(title: "ইমেইলের কোড", subtitle: "\(pattern) ঠিকানায় একটা কোড পাঠানো হয়েছে।", label: "কোড",
                      button: "লগইন করুন", keyboard: .numberPad)
        default:
            return Ui(title: "Telegram-এ লগইন করুন",
                      subtitle: "যে নম্বরে আপনার Telegram অ্যাকাউন্ট আছে সেটা দিন। আপনার ছবি এই অ্যাকাউন্ট থেকেই আপনার Gallery-তে যাবে।",
                      label: "ফোন নম্বর (+880…)", button: "কোড পাঠান", keyboard: .phonePad)
        }
    }

    private func submit() {
        let v = input
        guard !v.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        switch tg.auth {
        case .waitCode: model.submitCode(v)
        case .waitPassword: model.submitPassword(v)
        case .waitEmail: model.submitEmail(v)
        case .waitEmailCode: model.submitEmailCode(v)
        default: model.submitPhone(v)
        }
    }
}

private struct OptionsStep: View {
    @EnvironmentObject private var model: AppModel
    @State private var existing = Prefs.shared.backupExisting
    @State private var original = Prefs.shared.originalQuality
    @State private var live = Prefs.shared.keepLivePhotos
    @State private var wifi = Prefs.shared.wifiOnly

    var body: some View {
        StepPage(icon: "slider.horizontal.3", title: "কীভাবে ব্যাকআপ হবে?",
                 subtitle: "পরে সেটিংস থেকে বদলানো যাবে।", button: "পরের ধাপ", onButton: {
                     let p = model.prefs
                     p.backupExisting = existing
                     p.originalQuality = original
                     p.keepLivePhotos = live
                     p.wifiOnly = wifi
                     model.step = 4
                 }) {
            SectionLabel(text: "কোন ছবি")
            ChoiceCard(selected: existing, title: "আগের সব + নতুন", text: "ফোনে এখন যা আছে সব, আর এরপর থেকে নতুনগুলোও") { existing = true }
            ChoiceCard(selected: !existing, title: "শুধু এখন থেকে নতুনগুলো", text: "আগের ছবি বাদ, আজ থেকে তোলা/আসা ছবি যাবে") { existing = false }
            SectionLabel(text: "কোয়ালিটি").padding(.top, 6)
            ChoiceCard(selected: !original, title: "গ্যালারি ভিউ", text: "Telegram-এ সুন্দর ছবি/ভিডিও হিসেবে দেখাবে, একটু কমপ্রেস হয়, আপলোড দ্রুত") { original = false }
            ChoiceCard(selected: original, title: "অরিজিনাল ফাইল", text: "পুরো কোয়ালিটি আর ছবির সব তথ্য ঠিক রেখে ফাইল হিসেবে যাবে") { original = true }
            SectionLabel(text: "Live Photo").padding(.top, 6)
            ChoiceCard(selected: live, title: "হুবহু Live Photo", text: "আসল ছবি + তার ভিডিও অংশ দুটোই যাবে, ফেরত আনলে Live Photo-ই হবে") { live = true }
            ChoiceCard(selected: !live, title: "শুধু ছবিটা", text: "নড়াচড়ার অংশ বাদ, জায়গা আর ডাটা কম লাগবে") { live = false }
            SectionLabel(text: "ইন্টারনেট").padding(.top, 6)
            ChoiceCard(selected: !wifi, title: "Wi-Fi ও মোবাইল ডাটা", text: "যেকোনো ইন্টারনেটে আপলোড হবে") { wifi = false }
            ChoiceCard(selected: wifi, title: "শুধু Wi-Fi", text: "মোবাইল ডাটা খরচ হবে না") { wifi = true }
        }
    }
}

private struct ChoiceCard: View {
    @Environment(\.palette) private var pal
    let selected: Bool
    let title: String
    let text: String
    let onTap: () -> Void
    var body: some View {
        Button(action: onTap) {
            CardBox(radius: 16, highlighted: selected) {
                HStack(spacing: 12) {
                    Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                        .foregroundStyle(selected ? pal.accent : .secondary).font(.title3)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(title).font(.body.weight(.semibold)).foregroundStyle(.primary)
                        Text(text).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.leading)
                    }
                    Spacer(minLength: 0)
                }
                .padding(14)
            }
        }
        .buttonStyle(.plain)
    }
}

private struct FinishStep: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.scenePhase) private var phase
    @State private var refresh = UIApplication.shared.backgroundRefreshStatus == .available

    var body: some View {
        StepPage(icon: "archivebox", title: "প্রায় শেষ!",
                 subtitle: "শুরু চাপলে অ্যাপ নিজেই \"Gallery\" গ্রুপ তৈরি করবে, Topics চালু করবে আর Archive-এ রেখে দেবে।",
                 button: "ব্যাকআপ শুরু করুন", busy: model.creating, onButton: { model.finishSetup() }) {
            CardBox {
                VStack(alignment: .leading, spacing: 0) {
                    NumberedStep(n: 1, done: refresh, title: "Background App Refresh চালু রাখুন",
                                 text: "এটা বন্ধ থাকলে অ্যাপ বন্ধ অবস্থায় iPhone ছবি আপলোড করতে দেবে না") {
                        if !refresh {
                            Button("সেটিংস খুলুন") { openSystemSettings() }.liquidGlassButton().padding(.top, 4)
                        }
                    }
                    NumberedStep(n: 2, done: false, title: "Gallery তৈরি ও Archive",
                                 text: "নিচের বাটন চাপলেই হয়ে যাবে, আপনাকে কিছু করতে হবে না") { EmptyView() }
                }
            }
            if let e = model.createError { Text(e).font(.subheadline).foregroundStyle(.red) }
            Text("প্রতিটা অ্যালবামের জন্য Gallery-তে আলাদা Topic তৈরি হবে আর ছবি-ভিডিওগুলো সেখানে জমা হবে।")
                .font(.subheadline).foregroundStyle(.secondary)
        }
        .onChange(of: phase) { _, p in
            if p == .active { refresh = UIApplication.shared.backgroundRefreshStatus == .available }
        }
    }
}
