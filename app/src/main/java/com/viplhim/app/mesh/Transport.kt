package com.viplhim.app.mesh

interface Transport {
    val name: String
    fun isAvailable(): Boolean
    fun neighborCount(): Int
    fun start(onPacket: (fromId: String, data: ByteArray) -> Unit, onNeighborsChanged: () -> Unit)
    fun stop()
    fun send(data: ByteArray, exceptId: String?)
}
