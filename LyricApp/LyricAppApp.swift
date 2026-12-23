//
//  LyricAppApp.swift
//  LyricApp
//
//  Created by John Kiesling on 10.10.26.
//

import SwiftUI

@main
struct LyricAppApp: App {
    private let hostModel = AudioUnitHostModel()

    var body: some Scene {
        WindowGroup {
            ContentView(hostModel: hostModel)
        }
    }
}
