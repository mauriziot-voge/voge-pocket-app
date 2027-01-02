// The part of Mediabunny (MPL 2.0, https://github.com/Vanilagy/mediabunny) that «Il film del giro» uses, as window.Media.
import {
  Input, CustomSource, BlobSource, MP4, QTFF, EncodedPacketSink, CanvasSink,
  Output, Mp4OutputFormat, BufferTarget, EncodedVideoPacketSource, EncodedAudioPacketSource, CanvasSource,
  getFirstEncodableVideoCodec, QUALITY_HIGH,
} from 'mediabunny';
window.Media = {
  Input, CustomSource, BlobSource, FORMATS: [MP4, QTFF], EncodedPacketSink, CanvasSink,
  Output, Mp4OutputFormat, BufferTarget, EncodedVideoPacketSource, EncodedAudioPacketSource, CanvasSource,
  getFirstEncodableVideoCodec, QUALITY_HIGH,
};
