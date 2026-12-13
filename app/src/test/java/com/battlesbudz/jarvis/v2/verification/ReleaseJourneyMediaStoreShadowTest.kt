package com.battlesbudz.jarvis.v2.verification

// Both journeys originally migrated into this class returned to the
// instrumented suite: test13 (Robolectric's ImageDecoder shadow accepts
// the corrupt-image fixture the platform decoder must reject) and
// test32 (the Downloads shadow does not round-trip bytes written via
// openOutputStream into the importer's openInputStream readback).
// The class is retained as an empty shell so the file history stays
// readable; it declares no tests.
