package io.sourceradar.core.network

import android.content.Context

/** 网络层装配结果。core:data 只依赖这一层，不直接接触 OkHttp/Apollo 具体类型。 */
data class NetworkBundle(
    val credentials: CredentialStore,
    val rest: RestDataSource,
    val graphql: GraphqlDataSource,
    val tokenVerifier: TokenVerifier,
    val resources: ResourceDataSource,
    val search: SearchDataSource,
    val feed: FeedDataSource,
    val diagnostics: NetworkDiagnostics,
    val rateMonitor: RateLimitMonitor,
)

/**
 * 一次性装配两个 client 与数据源。
 * core:data 通过它拿数据源，无需在自身 classpath 暴露 OkHttpClient / ApolloClient。
 */
object NetworkBootstrap {
    fun build(context: Context, rateMonitor: RateLimitMonitor): NetworkBundle {
        val app = context.applicationContext
        val credentials = CredentialStore(app)
        val restClient = NetworkClients.restClient(app, credentials, rateMonitor)
        val apolloClient = NetworkClients.apolloClient(credentials)
        val cdnClient = NetworkClients.cdnClient()
        return NetworkBundle(
            credentials = credentials,
            rest = RestDataSource(restClient, RateGate.coreGate()),
            graphql = GraphqlDataSource(apolloClient, rateMonitor),
            tokenVerifier = TokenVerifier(restClient, rateMonitor),
            resources = ResourceDataSource(restClient, RateGate.coreGate()),
            search = SearchDataSource(restClient, RateGate.searchGate()),
            feed = FeedDataSource(
                apiClient = restClient,
                cdnClient = cdnClient,
                // 取数轨迹落盘，诊断页展示「上一轮到底拿到了什么」
                traceFile = java.io.File(app.filesDir, "feed_trace.txt"),
            ),
            diagnostics = NetworkDiagnostics(apiClient = restClient, cdnClient = cdnClient),
            rateMonitor = rateMonitor,
        )
    }
}
