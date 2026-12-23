//
//  LyricAppExtensionMainView.swift
//  LyricAppExtension
//
//  Created by John Kiesling on 10.10.26.
//

import SwiftUI

struct LyricAppExtensionMainView: View {
    var parameterTree: ObservableAUParameterGroup
    
    var body: some View {
        VStack {
            ParameterSlider(param: parameterTree.global.midiNoteNumber)
                .padding()
            MomentaryButton(
                "Play note",
                param: parameterTree.global.sendNote
            )
        }
    }
}
