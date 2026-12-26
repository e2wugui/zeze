package Zeze.Netty;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import harness.Fast;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.multipart.FileUpload;
import io.netty.handler.codec.http.multipart.InterfaceHttpPostRequestDecoder;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@Fast
public class TestRawUploadNamedFields {
	@Test
	void overlappingUploadsKeepSeparateFilesAndDecoders() throws Exception {
		var channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter());
		var server = new HttpServer();
		var first = new HttpExchange(server, channel.pipeline().firstContext());
		var second = new HttpExchange(server, channel.pipeline().firstContext());
		var files = new java.util.ArrayList<String>();
		var handler = new HttpFileUploadHandle() {
			@Override
			public void onFileCompleted(HttpExchange x, FileUpload file) {
				files.add(file.getFilename());
			}

			@Override
			public void onEndRequest(HttpExchange x, InterfaceHttpPostRequestDecoder decoder) {
			}
		};
		var proceed = new CountDownLatch(1);
		var begun = new CompletableFuture<FileUpload>();
		var done = new CompletableFuture<Void>();
		first.request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/?filename=first");
		second.request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/?filename=second");
		var worker = Thread.startVirtualThread(() -> {
			try {
				handler.onBeginStream(first, 0, 0, 0);
				begun.complete(channel.attr(HttpFileUploadHandle.fileUploadKey).get());
				assertTrue(proceed.await(10, TimeUnit.SECONDS));
				handler.onEndStream(first);
				done.complete(null);
			} catch (Throwable e) {
				begun.completeExceptionally(e);
				done.completeExceptionally(e);
			}
		});
		try {
			var a = begun.get(10, TimeUnit.SECONDS);
			handler.onBeginStream(second, 0, 0, 0);
			var b = channel.attr(HttpFileUploadHandle.fileUploadKey).get();
			assertNotNull(b);
			proceed.countDown();
			done.get(10, TimeUnit.SECONDS);
			assertEquals(List.of("first"), files);
			assertEquals(0, a.refCnt());
			HttpFileUploadHandle.releaseChannelFileUpload(first);
			assertSame(b, channel.attr(HttpFileUploadHandle.fileUploadKey).get());
			handler.onEndStream(second);
			assertEquals(List.of("first", "second"), files);
			assertEquals(0, b.refCnt());

			for (var x : List.of(first, second)) {
				x.request.headers().set("Content-Type", "multipart/form-data; boundary=abc");
				handler.onBeginStream(x, 0, 0, 0);
			}
			var decoder = handler.getDecoder(second);
			assertNotNull(decoder);
			assertNotSame(decoder, handler.getDecoder(first));
			HttpMultipartHandle.destroyChannelDecoder(first);
			assertSame(decoder, handler.getDecoder(second));
			assertSame(decoder, channel.attr(HttpMultipartHandle.decoderKey).get());
		} finally {
			proceed.countDown();
			assertTrue(worker.join(java.time.Duration.ofSeconds(10)));
			for (var x : List.of(first, second)) {
				HttpFileUploadHandle.releaseChannelFileUpload(x);
				HttpMultipartHandle.destroyChannelDecoder(x);
			}
			channel.finishAndReleaseAll();
			server.close();
		}
	}

	@Test
	void namedCollectionAndSingleFieldQueriesExposeTheSameRawUpload() throws Exception {
		var observed = new AtomicBoolean();
		var handler = new HttpFileUploadHandle() {
			@Override
			public void onEndRequest(HttpExchange exchange, InterfaceHttpPostRequestDecoder decoder) {
				var file = decoder.getBodyHttpData(getFileNameQueryKey());
				assertNotNull(file);
				assertEquals(List.of(file), decoder.getBodyHttpDatas(getFileNameQueryKey()));
				assertEquals(List.of(file), decoder.getBodyHttpDatas());
				assertTrue(decoder.getBodyHttpDatas("other").isEmpty());
				assertNull(decoder.getBodyHttpData("other"));
				assertTrue(decoder.hasNext());
				assertSame(file, decoder.next());
				assertFalse(decoder.hasNext());
				assertNull(decoder.next());
				observed.set(true);
			}
		};
		var channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter());
		var exchange = new HttpExchange(new HttpServer(), channel.pipeline().firstContext());
		try {
			exchange.request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/?filename=photo.dat");
			handler.onBeginStream(exchange, 0, 2, 3);
			var content = new DefaultHttpContent(Unpooled.wrappedBuffer(new byte[]{1, 2, 3}));
			try {
				handler.onStreamContent(exchange, content);
			} finally {
				content.release();
			}
			handler.onEndStream(exchange);
			assertTrue(observed.get());
		} finally {
			HttpFileUploadHandle.releaseChannelFileUpload(exchange);
			channel.finishAndReleaseAll();
		}
	}
}
