package io.github.iverlein.kodama.core

import io.github.iverlein.kodama.connector.dodo.DodoConnector
import io.github.iverlein.kodama.connector.glovo.GlovoConnector
import io.github.iverlein.kodama.connector.greentaxi.GreenTaxiConnector
import io.github.iverlein.kodama.connector.pachca.PachcaConnector

/** Every connector this build carries. A new one is added here. */
object Connectors {
    val all: List<Connector> = listOf(PachcaConnector, DodoConnector, GlovoConnector, GreenTaxiConnector) + ExtraConnectors.list

    fun byId(id: String): Connector? = all.firstOrNull { it.id == id }
}
