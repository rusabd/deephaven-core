//
// Copyright (c) 2016-2026 Deephaven Data Labs and Patent Pending
//
package io.deephaven.server.console.completer;

import com.google.rpc.Code;
import io.deephaven.engine.context.QueryScope;
import io.deephaven.engine.table.ColumnDefinition;
import io.deephaven.engine.table.Table;
import io.deephaven.engine.util.ScriptSession;
import io.deephaven.proto.backplane.script.grpc.*;
import io.deephaven.proto.util.Exceptions;
import io.deephaven.server.session.SessionCloseableObserver;
import io.deephaven.server.session.SessionState;
import io.grpc.stub.StreamObserver;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.deephaven.extensions.barrage.util.GrpcUtil.safelyComplete;
import static io.deephaven.extensions.barrage.util.GrpcUtil.safelyOnNext;

/**
 * Autocomplete observer for OCI Logging Query Language (LQL) sessions in the Deephaven Web IDE.
 */
public class LqlAutoCompleteObserver extends SessionCloseableObserver<AutoCompleteResponse>
        implements StreamObserver<AutoCompleteRequest> {

    // LSP CompletionItemKind values
    private static final int KIND_FUNCTION = 3;
    private static final int KIND_FIELD = 5;
    private static final int KIND_VARIABLE = 6;
    private static final int KIND_KEYWORD = 14;

    private static final List<String> KEYWORDS = List.of(
            "search", "where", "top", "sort", "dedup", "select", "extend",
            "count", "summarize", "by", "as", "asc", "desc", "and", "or", "not",
            "true", "false", "null");

    private static final List<String> FUNCTIONS = List.of(
            "contains_ci", "contains_cs", "rounddown", "time_format", "concat",
            "upper", "lower", "substr", "isnull", "isnotnull",
            "sum", "avg", "min", "max", "count", "first", "last");

    private static final List<String> SPECIAL_IDENTIFIERS = List.of(
            "logContent", "query.from", "query.to");

    public LqlAutoCompleteObserver(SessionState session, StreamObserver<AutoCompleteResponse> responseObserver) {
        super(session, responseObserver);
    }

    @Override
    public void onNext(AutoCompleteRequest value) {
        switch (value.getRequestCase()) {
            case OPEN_DOCUMENT:
            case CHANGE_DOCUMENT:
            case CLOSE_DOCUMENT:
                break;
            case REQUEST_NOT_SET:
                throw Exceptions.statusRuntimeException(Code.INVALID_ARGUMENT, "Autocomplete command missing request");
            default: {
                final io.deephaven.proto.backplane.grpc.Ticket consoleId =
                        value.hasConsoleId() ? value.getConsoleId() : value.getGetCompletionItems().getConsoleId();
                final SessionState.ExportObject<ScriptSession> exportedConsole =
                        session.getExport(consoleId, "consoleId");
                session.nonExport()
                        .require(exportedConsole)
                        .onError(responseObserver)
                        .submit(() -> handleRequest(value, exportedConsole));
            }
        }
    }

    private void handleRequest(AutoCompleteRequest request, SessionState.ExportObject<ScriptSession> exportedConsole) {
        final int requestId =
                request.getRequestId() > 0 ? request.getRequestId() : request.getGetCompletionItems().getRequestId();
        final AutoCompleteResponse.Builder response = AutoCompleteResponse.newBuilder()
                .setSuccess(true)
                .setRequestId(requestId);

        switch (request.getRequestCase()) {
            case GET_COMPLETION_ITEMS:
                response.setCompletionItems(buildCompletions(requestId, request.getGetCompletionItems(),
                        exportedConsole.get()));
                break;
            case GET_SIGNATURE_HELP:
                response.setSignatures(GetSignatureHelpResponse.getDefaultInstance());
                break;
            case GET_HOVER:
                response.setHover(
                        GetHoverResponse.newBuilder().setContents(MarkupContent.getDefaultInstance()).build());
                break;
            case GET_DIAGNOSTIC:
                response.setDiagnostic(GetPullDiagnosticResponse.getDefaultInstance());
                break;
            default:
                break;
        }
        safelyOnNext(responseObserver, response.build());
    }

    private static GetCompletionItemsResponse buildCompletions(
            int requestId,
            GetCompletionItemsRequest request,
            ScriptSession scriptSession) {
        final Map<String, CompletionItem> items = new LinkedHashMap<>();
        final Position pos = request.getPosition();
        final DocumentRange range = DocumentRange.newBuilder().setStart(pos).setEnd(pos).build();

        for (String kw : KEYWORDS) {
            items.put(kw, item(kw, kw, KIND_KEYWORD, "LQL keyword", range));
        }
        for (String fn : FUNCTIONS) {
            items.put(fn + "()", item(fn, fn + "()", KIND_FUNCTION, "LQL function", range));
        }
        for (String special : SPECIAL_IDENTIFIERS) {
            items.put(special, item(special, special, KIND_VARIABLE, "LQL built-in", range));
        }

        final QueryScope scope = scriptSession.getQueryScope();
        final Map<String, Object> tables = scope.toMap((n, v) -> v instanceof Table);
        for (Map.Entry<String, Object> entry : tables.entrySet()) {
            final String tableName = entry.getKey();
            items.putIfAbsent("table:" + tableName,
                    item(tableName, "\"" + tableName + "\"", KIND_VARIABLE, "Log stream table", range));
            final Table table = (Table) entry.getValue();
            for (ColumnDefinition<?> col : table.getDefinition().getColumns()) {
                final String colName = col.getName();
                items.putIfAbsent("col:" + colName,
                        item(colName, colName, KIND_FIELD, col.getDataType().getSimpleName() + " column", range));
            }
        }

        return GetCompletionItemsResponse.newBuilder()
                .setSuccess(true)
                .setRequestId(requestId)
                .addAllItems(items.values())
                .build();
    }

    private static CompletionItem item(
            String label,
            String insertText,
            int kind,
            String detail,
            DocumentRange range) {
        return CompletionItem.newBuilder()
                .setLabel(label)
                .setFilterText(label)
                .setTextEdit(TextEdit.newBuilder().setRange(range).setText(insertText).build())
                .setInsertTextFormat(1)
                .setKind(kind)
                .setDetail(detail)
                .build();
    }

    @Override
    public void onError(Throwable t) {
        // ignore
    }

    @Override
    public void onCompleted() {
        safelyComplete(responseObserver);
    }
}
