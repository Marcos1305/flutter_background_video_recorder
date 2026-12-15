import 'package:flutter/services.dart';
import 'package:flutter_background_video_recorder/flutter_bvr.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  const channel = MethodChannel('flutter_background_video_recorder');
  final calls = <String>[];

  setUp(() {
    calls.clear();
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, (call) async {
      calls.add(call.method);
      return call.method == 'resetVideoRecording' ? true : null;
    });
  });

  tearDown(() {
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(channel, null);
  });

  test('resetVideoRecording asks the native side to reset the recorder',
      () async {
    final result = await FlutterBackgroundVideoRecorder().resetVideoRecording();

    expect(result, isTrue);
    expect(calls, ['resetVideoRecording']);
  });
}
