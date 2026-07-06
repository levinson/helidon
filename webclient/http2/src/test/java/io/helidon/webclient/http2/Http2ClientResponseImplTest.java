/*
 * Copyright (c) 2026 Oracle and/or its affiliates.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.helidon.webclient.http2;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import io.helidon.http.ClientRequestHeaders;
import io.helidon.http.ClientResponseHeaders;
import io.helidon.http.ClientResponseTrailers;
import io.helidon.http.Status;
import io.helidon.http.media.MediaContext;
import io.helidon.webclient.api.ClientUri;
import io.helidon.webclient.api.HttpClientConfig;
import io.helidon.webclient.api.ReleasableResource;

import org.junit.jupiter.api.Test;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.CoreMatchers.sameInstance;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class Http2ClientResponseImplTest {
    @Test
    void inputStreamReadsDirectlyIntoCallerBuffer() throws IOException {
        byte[] content = "response content".getBytes(StandardCharsets.UTF_8);
        var delegate = new TrackingInputStream(content);
        var closeCalls = new AtomicInteger();
        var response = response(delegate, closeCalls);
        byte[] target = new byte[content.length + 4];

        try (InputStream input = response.inputStream()) {
            int read = input.read(target, 2, content.length);

            assertThat(read, is(content.length));
            assertThat(delegate.destination(), sameInstance(target));
            assertThat(Arrays.copyOfRange(target, 2, 2 + content.length), is(content));
        }

        assertThat(closeCalls.get(), is(1));
        assertThat(delegate.closeCalls(), is(1));
    }

    @Test
    void inputStreamClosesResponseAtEndOfStream() throws IOException {
        var complete = new CompletableFuture<Void>();
        var closeCalls = new AtomicInteger();
        var delegate = new TrackingInputStream(new byte[] {1});
        var response = response(delegate, complete, closeCalls);
        InputStream input = response.inputStream();

        assertThat(input.read(), is(1));
        assertThat(input.read(), is(-1));
        assertThat(complete.isDone(), is(true));
        assertThat(closeCalls.get(), is(1));

        input.close();
        assertThat(closeCalls.get(), is(1));
        assertThat(delegate.closeCalls(), is(1));
    }

    @Test
    void inputStreamHonorsBulkReadContract() throws IOException {
        var delegate = new TrackingInputStream(new byte[0]);
        var closeCalls = new AtomicInteger();
        InputStream input = response(delegate, closeCalls).inputStream();

        assertThat(input.read(), is(-1));

        byte[] target = new byte[1];
        assertThat(input.read(target, 0, 0), is(0));
        assertThrows(IndexOutOfBoundsException.class, () -> input.read(target, 1, 1));
        assertThrows(NullPointerException.class, () -> input.read(null, 0, 1));
        assertThat(delegate.destination(), nullValue());
        assertThat(closeCalls.get(), is(1));
        assertThat(delegate.closeCalls(), is(1));
    }

    @Test
    void inputStreamClosesResponseWhenDelegateCloseFails() throws IOException {
        var delegate = new FailingCloseInputStream();
        var complete = new CompletableFuture<Void>();
        var closeCalls = new AtomicInteger();
        InputStream input = response(delegate, complete, closeCalls).inputStream();

        IOException exception = assertThrows(IOException.class, input::close);

        assertThat(exception.getMessage(), is("delegate close failed"));
        assertThat(delegate.closeCalls(), is(1));
        assertThat(complete.isDone(), is(true));
        assertThat(closeCalls.get(), is(1));

        input.close();
        assertThat(delegate.closeCalls(), is(1));
        assertThat(closeCalls.get(), is(1));
    }

    private static Http2ClientResponseImpl response(InputStream inputStream, AtomicInteger closeCalls) {
        return response(inputStream, new CompletableFuture<>(), closeCalls);
    }

    private static Http2ClientResponseImpl response(InputStream inputStream,
                                                    CompletableFuture<Void> complete,
                                                    AtomicInteger closeCalls) {
        return new Http2ClientResponseImpl(mock(HttpClientConfig.class),
                                           Status.OK_200,
                                           mock(ClientRequestHeaders.class),
                                           mock(ClientResponseHeaders.class),
                                           CompletableFuture.completedFuture(ClientResponseTrailers.create()),
                                           inputStream,
                                           mock(MediaContext.class),
                                           mock(ClientUri.class),
                                           mock(ReleasableResource.class),
                                           complete,
                                           closeCalls::incrementAndGet,
                                           1024);
    }

    private static final class TrackingInputStream extends InputStream {
        private final byte[] content;
        private int offset;
        private byte[] destination;
        private int closeCalls;

        private TrackingInputStream(byte[] content) {
            this.content = content;
        }

        @Override
        public int read() {
            if (offset == content.length) {
                return -1;
            }
            return content[offset++] & 0xff;
        }

        @Override
        public int read(byte[] bytes, int destinationOffset, int length) {
            destination = bytes;
            if (offset == content.length) {
                return -1;
            }
            int read = Math.min(length, content.length - offset);
            System.arraycopy(content, offset, bytes, destinationOffset, read);
            offset += read;
            return read;
        }

        @Override
        public void close() {
            closeCalls++;
        }

        private byte[] destination() {
            return destination;
        }

        private int closeCalls() {
            return closeCalls;
        }
    }

    private static final class FailingCloseInputStream extends InputStream {
        private int closeCalls;

        @Override
        public int read() {
            return -1;
        }

        @Override
        public void close() throws IOException {
            closeCalls++;
            throw new IOException("delegate close failed");
        }

        private int closeCalls() {
            return closeCalls;
        }
    }
}
