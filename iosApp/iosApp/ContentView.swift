// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/Kotlin/KMP-App-Template/blob/6b6d09e4f3f5e845116422d59b658791ed6149c6/iosApp/iosApp/ContentView.swift
// Modified for hmc (https://github.com/7pairs/hmc).

import UIKit
import SwiftUI
import Shared

struct ComposeView: UIViewControllerRepresentable {
    let owner: IosEntryOwner

    func makeCoordinator() -> BackGesture {
        BackGesture(owner: owner)
    }

    func makeUIViewController(context: Context) -> UIViewController {
        let controller = owner.makeViewController()
        let gesture = UIScreenEdgePanGestureRecognizer(
            target: context.coordinator, action: #selector(BackGesture.handle(_:))
        )
        gesture.edges = .left
        gesture.delegate = context.coordinator
        controller.view.addGestureRecognizer(gesture)
        return controller
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}

    final class BackGesture: NSObject, UIGestureRecognizerDelegate {
        private let owner: IosEntryOwner
        private var editorToken: Int32 = 0

        init(owner: IosEntryOwner) {
            self.owner = owner
        }

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            editorToken = owner.matchEditorToken
            return editorToken != 0
        }

        @objc func handle(_ gesture: UIScreenEdgePanGestureRecognizer) {
            if gesture.state == .ended {
                owner.requestBack(token: editorToken)
                editorToken = 0
            }
        }
    }
}

final class EntryOwner: ObservableObject {
    let kotlin: IosEntryOwner

    init() {
        kotlin = IosEntryOwner(container: IosChronicleKt.createIosContainer())
    }

    deinit {
        kotlin.close()
    }
}

struct ContentView: View {
    let owner: IosEntryOwner

    var body: some View {
        ComposeView(owner: owner)
            .ignoresSafeArea()
    }
}

#if DEBUG && HMC_RECREATION_CHECK
final class RecreationCheckOwner: ObservableObject {
    let kotlin = IosSaveRecreationCheck()

    deinit {
        kotlin.close()
    }
}

private struct RecreationCheckComposeView: UIViewControllerRepresentable {
    let owner: IosSaveRecreationCheck
    let onRecreate: () -> Void

    func makeUIViewController(context: Context) -> UIViewController {
        owner.makeViewController(onRecreate: onRecreate)
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

struct RecreationCheckView: View {
    @StateObject private var owner = RecreationCheckOwner()
    @State private var generation = 0

    var body: some View {
        RecreationCheckComposeView(owner: owner.kotlin, onRecreate: { generation += 1 })
            .id(generation)
            .ignoresSafeArea()
    }
}
#endif
