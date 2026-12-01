//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.server.console.lql;

import dagger.Module;
import dagger.Provides;
import dagger.multibindings.IntoMap;
import dagger.multibindings.StringKey;
import io.deephaven.engine.lql.LqlDeephavenSession;
import io.deephaven.engine.updategraph.OperationInitializer;
import io.deephaven.engine.updategraph.UpdateGraph;
import io.deephaven.engine.updategraph.impl.PeriodicUpdateGraph;
import io.deephaven.engine.util.ScriptSession;
import io.deephaven.plugin.type.ObjectTypeLookup;
import io.deephaven.server.console.ScriptSessionCacheInit;

import javax.inject.Named;

@Module
public class LqlConsoleSessionModule {
    @Provides
    @IntoMap
    @StringKey("lql")
    ScriptSession bindScriptSession(final LqlDeephavenSession lqlSession) {
        return lqlSession;
    }

    @Provides
    LqlDeephavenSession bindLqlSession(
            @Named(PeriodicUpdateGraph.DEFAULT_UPDATE_GRAPH_NAME) final UpdateGraph updateGraph,
            final OperationInitializer operationInitializer,
            final ObjectTypeLookup lookup,
            final ScriptSession.Listener listener,
            final ScriptSessionCacheInit ignored) {
        return LqlDeephavenSession.of(updateGraph, operationInitializer, lookup, listener);
    }
}
