//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.server.runner;

import dagger.Component;
import dagger.Module;
import dagger.Provides;
import dagger.multibindings.IntoMap;
import dagger.multibindings.StringKey;
import io.deephaven.engine.liveness.LivenessScope;
import io.deephaven.engine.liveness.LivenessScopeStack;
import io.deephaven.engine.lql.LqlDeephavenSession;
import io.deephaven.engine.testutil.testcase.FakeProcessEnvironment;
import io.deephaven.engine.updategraph.OperationInitializer;
import io.deephaven.engine.updategraph.UpdateGraph;
import io.deephaven.engine.updategraph.impl.PeriodicUpdateGraph;
import io.deephaven.engine.util.ScriptSession;
import io.deephaven.plugin.type.ObjectTypeLookup;
import io.deephaven.proto.backplane.grpc.Ticket;
import io.deephaven.proto.backplane.script.grpc.*;
import io.deephaven.proto.util.ExportTicketHelper;
import io.deephaven.server.console.ScriptSessionCacheInit;
import io.deephaven.server.log.LogModule;
import io.deephaven.server.plugin.AuthorizationProviderAdapterModule;
import io.deephaven.server.plugin.js.JsPluginNoopConsumerModule;
import io.deephaven.server.runner.scheduler.SchedulerDelegatingImplModule;
import io.deephaven.time.calendar.CalendarsFromConfigurationModule;
import io.deephaven.util.SafeCloseable;
import io.deephaven.util.process.ProcessEnvironment;
import io.grpc.stub.StreamObserver;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.inject.Named;
import javax.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end gRPC {@link ConsoleServiceGrpc} integration test verifying the LQL console type exposed to the Web IDE.
 */
public class LqlConsoleServiceTest extends DeephavenApiServerSingleAuthenticatedBase {

    @Module
    public interface LqlSampleConsoleTestModule {
        @Provides
        @IntoMap
        @StringKey("none")
        static ScriptSession provideDefaultTestLqlSession(LqlDeephavenSession session) {
            return session;
        }

        @Provides
        @IntoMap
        @StringKey("lql")
        static ScriptSession provideLqlSession(LqlDeephavenSession session) {
            return session;
        }

        @Provides
        static LqlDeephavenSession provideSessionInstance(
                @Named(PeriodicUpdateGraph.DEFAULT_UPDATE_GRAPH_NAME) UpdateGraph updateGraph,
                OperationInitializer operationInitializer,
                ObjectTypeLookup lookup,
                ScriptSession.Listener listener,
                ScriptSessionCacheInit ignored) {
            // Ensure the ScriptSession outlives ApplicationInjector's temporary LivenessScope in unit tests
            // (in production DeephavenApiServer.start() initializes ScriptSession before ApplicationInjector).
            try (SafeCloseable scope = LivenessScopeStack.open(new LivenessScope(true), false)) {
                return LqlDeephavenSession.of(updateGraph, operationInitializer, lookup, listener, true);
            }
        }
    }

    @Singleton
    @Component(modules = {
            DeephavenApiServerModule.class,
            DeephavenApiConfigModule.class,
            LogModule.class,
            LqlSampleConsoleTestModule.class,
            ServerBuilderInProcessModule.class,
            RpcServerStateInterceptor.Module.class,
            ExecutionContextUnitTestModule.class,
            RecordingErrorTransformerModule.class,
            JsPluginNoopConsumerModule.class,
            SchedulerDelegatingImplModule.class,
            CalendarsFromConfigurationModule.class,
            TestClientChannelFactoryModule.class,
            AuthorizationProviderAdapterModule.class
    })
    public interface LqlTestComponent extends TestComponent {
        @Component.Builder
        interface Builder extends TestComponent.Builder {
            @Override
            LqlTestComponent build();
        }
    }

    private ProcessEnvironment previousProcessEnvironment;

    @Before
    public void setUpProcessEnvironment() {
        previousProcessEnvironment = ProcessEnvironment.tryGet();
        ProcessEnvironment.set(FakeProcessEnvironment.INSTANCE, true);
    }

    @After
    public void tearDownProcessEnvironment() {
        if (previousProcessEnvironment == null) {
            ProcessEnvironment.clear();
        } else {
            ProcessEnvironment.set(previousProcessEnvironment, true);
        }
    }

    @Override
    protected TestComponent.Builder testComponentBuilder() {
        return DaggerLqlConsoleServiceTest_LqlTestComponent.builder();
    }

    @Test(timeout = 15000)
    public void consoleTypesStartExecuteAndAutocomplete() throws Exception {
        // 1. Web IDE queries available console types -> receives ["lql"]
        GetConsoleTypesResponse types = channel().consoleBlocking()
                .getConsoleTypes(GetConsoleTypesRequest.getDefaultInstance());
        assertThat(types.getConsoleTypesList()).containsExactly("lql");

        // 2. Start LQL console session
        Ticket consoleId = ExportTicketHelper.wrapExportIdInTicket(1);
        StartConsoleResponse started = channel().consoleBlocking().startConsole(
                StartConsoleRequest.newBuilder()
                        .setSessionType("lql")
                        .setResultId(consoleId)
                        .build());
        assertThat(started.getResultId()).isEqualTo(consoleId);

        // 3. Execute raw LQL query + named assignment directly through ConsoleService
        ExecuteCommandResponse execResp = channel().consoleBlocking().executeCommand(
                ExecuteCommandRequest.newBuilder()
                        .setConsoleId(consoleId)
                        .setCode("""
                                errors = search "application" | where level = 'ERROR'
                                search "errors" | summarize count(impact) as total by host
                                """)
                        .build());
        assertThat(execResp.getErrorMessage()).isEmpty();
        List<String> createdNames = execResp.getChanges().getCreatedList().stream()
                .map(f -> f.getFieldName())
                .toList();
        assertThat(createdNames).contains("errors", "result");

        // 4. Autocomplete returns LQL keywords, functions, tables, and columns
        CompletableFuture<AutoCompleteResponse> completionFuture = new CompletableFuture<>();
        StreamObserver<AutoCompleteRequest> reqStream = channel().console().autoCompleteStream(
                new StreamObserver<>() {
                    @Override
                    public void onNext(AutoCompleteResponse value) {
                        completionFuture.complete(value);
                    }

                    @Override
                    public void onError(Throwable t) {
                        completionFuture.completeExceptionally(t);
                    }

                    @Override
                    public void onCompleted() {}
                });
        reqStream.onNext(AutoCompleteRequest.newBuilder()
                .setRequestId(1)
                .setConsoleId(consoleId)
                .setGetCompletionItems(GetCompletionItemsRequest.newBuilder()
                        .setRequestId(1)
                        .setConsoleId(consoleId)
                        .build())
                .build());

        AutoCompleteResponse acResp = completionFuture.get(5, TimeUnit.SECONDS);
        assertThat(acResp.getSuccess()).isTrue();
        List<String> labels = acResp.getCompletionItems().getItemsList().stream()
                .map(CompletionItem::getLabel)
                .toList();
        assertThat(labels).contains("search", "summarize", "rounddown", "logContent", "application", "errors",
                "impact");
        reqStream.onCompleted();
    }
}
