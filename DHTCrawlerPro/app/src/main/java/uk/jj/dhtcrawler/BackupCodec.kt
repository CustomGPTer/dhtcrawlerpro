// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupSnapshot(val entries:List<Entry>, val preferences:Map<String,String>)

/** Authenticated, versioned catalogue archive. Plaintext is never written to external storage. */
object BackupCodec {
    const val MAX_PLAIN=16*1024*1024
    private const val MAX_FILE=MAX_PLAIN+64
    private val magic="DHTCBK01".toByteArray(Charsets.US_ASCII)
    private val random=SecureRandom()
    val preferenceKeys=setOf("vpnNotice","metered","compact","historyEnabled","history","presets","blocked","allowed")
    private val categories=setOf("Video","Audio","Books","Applications","Images","Other")

    fun write(output:OutputStream, passphrase:CharArray, snapshot:BackupSnapshot){
        require(passphrase.size in 8..128){"Choose a passphrase of 8–128 characters."}
        val bytes=LimitedBuffer(MAX_PLAIN)
        DataOutputStream(bytes).use { out ->
            require(snapshot.entries.size<=50_000)
            val settings=snapshot.preferences.filterKeys{it in preferenceKeys}
            out.writeInt(settings.size)
            settings.toSortedMap().forEach{(key,value)->putText(out,key,40);putText(out,value,200_000)}
            out.writeInt(snapshot.entries.size)
            for(e in snapshot.entries){ validate(e);putText(out,e.hash,40);putText(out,e.title,2000);out.writeLong(e.size);putText(out,e.files,1_000_000);putText(out,e.category,40);out.writeLong(e.added);out.writeBoolean(e.favourite);out.writeLong(e.checked);out.writeInt(e.peers);out.writeInt(e.seeds) }
        }
        val plain=bytes.toByteArray();val salt=ByteArray(16).also(random::nextBytes);val nonce=ByteArray(12).also(random::nextBytes);val header=magic+salt+nonce
        try { val cipher=cipher(Cipher.ENCRYPT_MODE,passphrase,salt,nonce,header);val encrypted=cipher.doFinal(plain);output.write(header);output.write(encrypted);output.flush() } finally { plain.fill(0);bytes.clear() }
    }

    fun read(input:InputStream, passphrase:CharArray):BackupSnapshot{
        require(passphrase.size in 8..128){"Enter the backup passphrase."}
        val buffer=LimitedBuffer(MAX_FILE);val chunk=ByteArray(8192)
        while(true){val n=input.read(chunk);if(n<0)break;if(n>0)buffer.write(chunk,0,n)}
        val all=buffer.toByteArray();buffer.clear();require(all.size>=52&&all.copyOfRange(0,8).contentEquals(magic)){"This is not a supported DHT Crawler backup."}
        val header=all.copyOfRange(0,36);val salt=all.copyOfRange(8,24);val nonce=all.copyOfRange(24,36)
        val plain=try{cipher(Cipher.DECRYPT_MODE,passphrase,salt,nonce,header).doFinal(all,36,all.size-36)}catch(_:javax.crypto.AEADBadTagException){error("Incorrect passphrase or damaged backup.")}
        try {
            require(plain.size<=MAX_PLAIN)
            DataInputStream(ByteArrayInputStream(plain)).use { data ->
                val settings=LinkedHashMap<String,String>();val prefsCount=data.readInt();require(prefsCount in 0..preferenceKeys.size)
                repeat(prefsCount){val key=getText(data,40);val value=getText(data,200_000);require(key in preferenceKeys && key !in settings);settings[key]=value}
                val count=data.readInt();require(count in 0..50_000);val entries=ArrayList<Entry>(count);val hashes=HashSet<String>()
                repeat(count){val e=Entry(getText(data,40),getText(data,2000),data.readLong(),getText(data,1_000_000),getText(data,40),data.readLong(),data.readBoolean(),data.readLong(),data.readInt(),data.readInt());validate(e);require(hashes.add(e.hash)){"Backup contains duplicate entries."};entries.add(e)}
                require(data.read()==-1){"Unexpected backup data."};return BackupSnapshot(entries,settings)
            }
        } finally { plain.fill(0) }
    }

    private fun validate(e:Entry){require(e.hash.matches(Regex("[0-9a-f]{40}"))&&e.title.isNotBlank()&&e.title.length<=500&&e.files.length<=250_000&&e.category in categories&&e.size>=-1&&e.added>=0&&e.checked>=0&&e.peers>=-1&&e.seeds>=-1){"Invalid catalogue record."}}
    private fun cipher(mode:Int,pass:CharArray,salt:ByteArray,nonce:ByteArray,aad:ByteArray):Cipher{
        val spec=PBEKeySpec(pass,salt,210_000,256);val key=try{SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded}finally{spec.clearPassword()}
        return try{Cipher.getInstance("AES/GCM/NoPadding").apply{init(mode,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce));updateAAD(aad)}}finally{key.fill(0)}
    }
    private fun putText(out:DataOutputStream,value:String,limit:Int){val bytes=value.toByteArray(Charsets.UTF_8);require(bytes.size<=limit){"Backup field exceeds safe limits."};out.writeInt(bytes.size);out.write(bytes)}
    private fun getText(input:DataInputStream,limit:Int):String{val size=input.readInt();require(size in 0..limit&&size<=input.available()){ "Invalid backup field." };val bytes=ByteArray(size);input.readFully(bytes);return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()}
    private class LimitedBuffer(private val limit:Int):ByteArrayOutputStream(){override fun write(b:Int){require(count<limit){"Backup exceeds 16 MiB safety limit."};super.write(b)};override fun write(b:ByteArray,off:Int,len:Int){require(len>=0&&count.toLong()+len<=limit){"Backup exceeds 16 MiB safety limit."};super.write(b,off,len)};fun clear(){buf.fill(0);reset()}}
}

object ExportCodec {
    /** CSV text cells are quoted and cannot start a spreadsheet formula. */
    fun csvCell(value:String):String {val safe=if(value.trimStart().firstOrNull() in listOf('=','+','-','@')||value.firstOrNull() in listOf('\t','\r','\n')) "'$value" else value;return "\"${safe.replace("\"","\"\"")}\""}
    fun csvRow(e:Entry):String=listOf(e.hash,e.title,if(e.size<0)"" else e.size.toString(),e.category,e.files,if(e.favourite)"Yes" else "No",e.added.toString(),if(e.checked==0L)"" else e.checked.toString(),if(e.peers<0)"" else e.peers.toString(),if(e.seeds<0)"" else e.seeds.toString()).joinToString(",",transform=::csvCell)
    const val csvHeader="Infohash,Title,Bytes,Category,Files,Favourite,Added UTC ms,Checked UTC ms,Peer reports,Estimated seeds"
}
