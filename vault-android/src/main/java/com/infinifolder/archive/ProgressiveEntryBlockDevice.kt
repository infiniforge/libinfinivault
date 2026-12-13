package com.infinifolder.archive

import java.io.*

/** Demand-decoded ranges, with at most 4 MiB of requested blocks. Never stages the whole entry. */
internal class ProgressiveEntryBlockDevice(override val size: Long, private val open: () -> InputStream): BlockDevice {
    override val isReadOnly = true
    private val blockSize=64*1024
    private val blocks=object:LinkedHashMap<Long,ByteArray>(64,0.75f,true) {
        override fun removeEldestEntry(entry:MutableMap.MutableEntry<Long,ByteArray>?)=size>64
    }
    private var input:InputStream?=null
    private var position=0L
    private var failure:IOException?=null
    private var closed=false
    internal val cachedBytes:Long @Synchronized get()=blocks.values.sumOf {it.size.toLong()}
    private fun block(index:Long):ByteArray {
        blocks[index]?.let {return it}
        val start=index*blockSize
        if(input==null || start<position) {input?.close();input=open();position=0}
        val discard=ByteArray(blockSize)
        while(position<start) {
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Archive range read cancelled")
            val n=input!!.read(discard,0,minOf(discard.size.toLong(),start-position).toInt())
            if(n<=0)throw EOFException("Archive entry ended while seeking to requested range")
            position+=n
        }
        val bytes=ByteArray(minOf(blockSize.toLong(),size-start).toInt());var at=0
        while(at<bytes.size) {
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Archive range read cancelled")
            val n=input!!.read(bytes,at,bytes.size-at)
            if(n<=0)throw EOFException("Archive entry ended before its declared size")
            at+=n;position+=n
        }
        if(position==size) {
            if(input!!.read()!=-1)throw IOException("Archive entry exceeds its declared size")
            input!!.close();input=null
        }
        blocks[index]=bytes
        return bytes
    }
    @Synchronized override fun readAt(offset:Long,buffer:ByteArray,dstOffset:Int,length:Int):Int {
        if(closed)throw IOException("Archive entry is closed")
        require(offset>=0 && dstOffset>=0 && length>=0 && dstOffset<=buffer.size-length)
        failure?.let {throw it}
        if(length==0 || offset>=size)return 0
        val count=minOf(length.toLong(),size-offset).toInt()
        try {
            var done=0
            while(done<count) {
                val at=offset+done;val data=block(at/blockSize);val inside=(at%blockSize).toInt()
                val n=minOf(count-done,data.size-inside)
                data.copyInto(buffer,dstOffset+done,inside,inside+n);done+=n
            }
            return count
        } catch(error:IOException) {failure=error;throw error}
    }
    override fun writeAt(offset:Long,buffer:ByteArray,srcOffset:Int,length:Int)=throw IOException("Archive entry is read-only")
    @Synchronized override fun close() {
        if(closed)return
        closed=true
        try {input?.close()}finally {input=null;blocks.clear()}
    }
}
