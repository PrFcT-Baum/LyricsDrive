//
//  LyricAppExtensionParameterAddresses.h
//  LyricAppExtension
//
//  Created by John Kiesling on 10.10.26.
//

#pragma once

#include <AudioToolbox/AUParameters.h>

typedef NS_ENUM(AUParameterAddress, LyricAppExtensionParameterAddress) {
    sendNote = 0,
    midiNoteNumber = 1
};
