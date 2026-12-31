package cn.xunhui.app

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import androidx.core.database.sqlite.transaction
import androidx.core.net.toUri
import androidx.core.graphics.scale
import com.google.gson.Gson
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.max

class History(context: Context) : SQLiteOpenHelper(context, "library.db", null, 4) {
    private val gson = Gson()
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE history (photo TEXT PRIMARY KEY, result TEXT, saved INTEGER DEFAULT 0, mark TEXT)")
        db.execSQL("CREATE TABLE downloads (uri TEXT PRIMARY KEY)")
        addAlbums(db)
    }
    private fun addAlbums(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE artists(photo TEXT PRIMARY KEY, name TEXT, manual INTEGER, better INTEGER, cleared INTEGER, checked INTEGER DEFAULT 1)")
        db.execSQL("CREATE TABLE albums(id TEXT PRIMARY KEY, name TEXT)")
        db.execSQL("CREATE TABLE members(album TEXT, photo TEXT, PRIMARY KEY(photo,album))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if(oldVersion<2) db.execSQL("ALTER TABLE history ADD COLUMN mark TEXT")
        if(oldVersion<3){
            addAlbums(db)
            db.rawQuery("SELECT photo,result,mark FROM history WHERE result IS NOT NULL OR mark IS NOT NULL",null).use { c->
                while(c.moveToNext()){
                    val result=runCatching { gson.fromJson(c.getString(1),Matches::class.java) }.getOrNull()
                    val mark=c.getString(2)
                    val key=c.getString(0)
                    db.storeInfo(key,ArtistInfo(result?.artist.orEmpty(),better=mark==Mark.BETTER.name,cleared=mark==Mark.NONE.name))
                }
            }
        }
        if(oldVersion<4){
            db.execSQL("UPDATE albums SET name=? WHERE id=? AND name='重试'",arrayOf(NO_RESULTS_NAME,RETRY_ALBUM))
            if(oldVersion>=3)db.execSQL("ALTER TABLE artists ADD COLUMN checked INTEGER DEFAULT 1")
            db.execSQL("UPDATE artists SET checked=0")
        }
    }

    private fun SQLiteDatabase.storeInfo(key:String,info:ArtistInfo){
        execSQL("INSERT OR REPLACE INTO artists(photo,name,manual,better,cleared) VALUES(?,?,?,?,?)",arrayOf<Any>(key,info.name,info.manual,info.better,info.cleared))
    }
    // Only invalidate old first-frame matches for GIFs visible with the current permissions.
    fun invalidateOldGifs(photos:List<Photo>){
        val gifs=photos.asSequence().filter {it.gif}.map {it.key}.toSet()
        if(gifs.isEmpty())return
        val old=mutableMapOf<String,String>()
        readableDatabase.rawQuery("SELECT photo,CASE WHEN manual=1 THEN '' ELSE name END FROM artists WHERE checked=0",null).use {c->
            while(c.moveToNext())if(c.getString(0) in gifs)old[c.getString(0)]=c.getString(1)
        }
        if(old.isEmpty())return
        writableDatabase.transaction {
            for((key,name) in old){
                execSQL("UPDATE artists SET name=CASE WHEN manual=1 THEN name ELSE '' END,better=0,checked=1 WHERE photo=?",arrayOf(key))
                execSQL("UPDATE history SET result=NULL,mark=CASE WHEN mark IN ('BETTER','SEARCHED') THEN 'RETRY' ELSE mark END WHERE photo=?",arrayOf(key))
                if(name.isNotBlank() && delete("members","photo=? AND album=?",arrayOf(key,artistAlbum(name)))>0){
                    execSQL("INSERT OR IGNORE INTO albums VALUES(?,?)",arrayOf(RETRY_ALBUM,NO_RESULTS_NAME))
                    execSQL("INSERT OR IGNORE INTO members VALUES(?,?)",arrayOf(RETRY_ALBUM,key))
                }
            }
        }
    }
    fun putInfo(changes:Map<String,ArtistInfo>){
        writableDatabase.transaction { changes.forEach { (key,info)->storeInfo(key,info) } }
    }
    fun artistInfo():Map<String,ArtistInfo> = buildMap {
        readableDatabase.rawQuery("SELECT photo,name,manual,better,cleared FROM artists",null).use {c->
            while(c.moveToNext())put(c.getString(0),ArtistInfo(c.getString(1),c.getInt(2)!=0,c.getInt(3)!=0,c.getInt(4)!=0))
        }
    }

    fun albumIndex():AlbumIndex {
        val names=mutableMapOf<String,String>()
        val members=mutableMapOf<String,MutableSet<String>>()
        readableDatabase.rawQuery("SELECT id,name FROM albums ORDER BY rowid DESC",null).use {c->
            while(c.moveToNext())names[c.getString(0)]=c.getString(1)
        }
        readableDatabase.rawQuery("SELECT album,photo FROM members",null).use {c->
            while(c.moveToNext())members.getOrPut(c.getString(1)){mutableSetOf()}.add(c.getString(0))
        }
        return AlbumIndex(names,members)
    }
    fun editAlbum(id:String,name:String){
        writableDatabase.execSQL("INSERT OR REPLACE INTO albums VALUES(?,?)",arrayOf(id,name))
    }
    fun removeAlbum(id:String){
        writableDatabase.transaction {
            delete("albums","id=?",arrayOf(id))
            delete("members","album=?",arrayOf(id))
        }
    }
    fun members(id:String,photos:List<Photo>,add:Boolean){
        writableDatabase.transaction {
            for(p in photos){
                if(add)execSQL("INSERT OR IGNORE INTO members VALUES(?,?)",arrayOf(id,p.key))
                else delete("members","album=? AND photo=?",arrayOf(id,p.key))
            }
        }
    }
    fun importAlbums(folders:Map<String,List<Photo>>){
        writableDatabase.transaction {
            for((path,pictures) in folders){
                val id="@device:"+path
                execSQL("INSERT OR IGNORE INTO albums VALUES(?,?)",arrayOf(id,albumName(path)))
                members(id,pictures,true)
            }
        }
    }
    fun classify(names:Map<String,String>){
        writableDatabase.transaction {
            execSQL("INSERT OR IGNORE INTO albums VALUES(?,?)",arrayOf(RETRY_ALBUM,NO_RESULTS_NAME))
            for((key,name) in names){
                val id=artistAlbum(name)
                if(name.isNotEmpty())execSQL("INSERT OR IGNORE INTO albums VALUES(?,?)",arrayOf(id,name))
                delete("members","photo=? AND (album=? OR album LIKE '@artist:%')",arrayOf(key,RETRY_ALBUM))
                execSQL("INSERT OR REPLACE INTO members VALUES(?,?)",arrayOf(id,key))
            }
        }
    }
    fun copyMembership(from:Photo,to:Photo){
        writableDatabase.execSQL("INSERT OR IGNORE INTO members SELECT album,? FROM members WHERE photo=?",arrayOf(to.key,from.key))
    }

    fun statuses(photos: List<Photo>): Map<String, Mark> = buildMap {
        val legacy=mutableSetOf<String>()
        readableDatabase.rawQuery("SELECT photo, result IS NOT NULL, saved, mark FROM history", null).use {
            while (it.moveToNext()) {
                val key=it.getString(0)
                put(key,when {
                    !it.isNull(3) -> Mark.valueOf(it.getString(3))
                    it.getInt(2)==1 -> Mark.SAVED
                    it.getInt(1)==0 -> Mark.RETRY
                    else -> { legacy.add(key); Mark.SEARCHED }
                })
            }
        }
        if(legacy.isNotEmpty()) for(p in photos)if(p.key in legacy){
            val mark=read(p)?.mark(p,Mark.SEARCHED) ?: Mark.SEARCHED
            writableDatabase.execSQL("UPDATE history SET mark=? WHERE photo=? AND mark IS NULL",arrayOf(mark.name,p.key))
            put(p.key,mark)
        }
    }
    fun downloads(): Set<String> = buildSet {
        readableDatabase.rawQuery("SELECT uri FROM downloads", null).use { while(it.moveToNext()) add(it.getString(0)) }
    }
    fun read(p: Photo): Matches? = readableDatabase.rawQuery("SELECT result FROM history WHERE photo=?", arrayOf(p.key)).use {
        if (it.moveToFirst() && !it.isNull(0)) runCatching { gson.fromJson(it.getString(0), Matches::class.java) }.getOrNull() else null
    }
    fun setMarks(changes: Map<String,Mark>) {
        writableDatabase.transaction {
            for((key,mark) in changes){
                execSQL("INSERT OR IGNORE INTO history(photo) VALUES(?)",arrayOf(key))
                execSQL("UPDATE history SET mark=? WHERE photo=?",arrayOf(mark.name,key))
            }
        }
    }
    fun record(p: Photo, result: Matches, mark: Mark) {
        setMarks(mapOf(p.key to mark))
        if (result.items.isNotEmpty() || result.sauceLimited) writableDatabase.execSQL("UPDATE history SET result=? WHERE photo=?",arrayOf(gson.toJson(result),p.key))
    }
    fun saved(s: Saved, oldMark: Mark) {
        writableDatabase.execSQL("INSERT OR IGNORE INTO downloads VALUES(?)",arrayOf(s.new.uri))
        setMarks(mapOf(s.new.key to s.newMark, s.old.key to s.originalMark(oldMark)))
    }
}

class Secrets(context: Context) {
    private val storage = context.getSharedPreferences("private", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "xunhui-credentials"
        (ks.getKey(alias,null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance("AES","AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }
    fun get(name: String): String = runCatching {
        val raw = Base64.decode(storage.getString(name, null) ?: return "", Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128, raw, 0,12))
        String(cipher.doFinal(raw,12,raw.size-12),Charsets.UTF_8)
    }.getOrDefault("")
    fun set(name: String, text: String) {
        if (text.isBlank()) { storage.edit { remove(name) }; return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        storage.edit { putString(name,Base64.encodeToString(cipher.iv+cipher.doFinal(text.toByteArray()),Base64.NO_WRAP)) }
    }
}

private const val VOLUME = MediaStore.VOLUME_EXTERNAL_PRIMARY
private val collection = Media.getContentUri(VOLUME)
fun Context.generation() = MediaStore.getGeneration(this,VOLUME)
fun Context.mediaVersion(): String = MediaStore.getVersion(this,VOLUME).orEmpty()

fun Context.photos(downloads: Set<String>): List<Photo> = buildList {
    val fields = arrayOf(Media._ID, Media.DATE_ADDED, Media.WIDTH, Media.HEIGHT, Media.RELATIVE_PATH,
        Media.GENERATION_ADDED, Media.OWNER_PACKAGE_NAME,Media.ORIENTATION,Media.SIZE,Media.MIME_TYPE)
    contentResolver.query(collection,fields,"is_pending=0 AND is_trashed=0",null,
        "date_added DESC, generation_added DESC, _id DESC")?.use { c ->
        while(c.moveToNext()){
            val uri = ContentUris.withAppendedId(collection,c.getLong(0)).toString()
            val swap = c.getInt(7)%180 != 0
            add(Photo(uri,c.getLong(1)*1000,c.getInt(if(swap)3 else 2),c.getInt(if(swap)2 else 3),
                c.getString(4).orEmpty(),c.getLong(5),uri in downloads || c.getString(6)==packageName,
                c.getLong(8),c.getString(9)=="image/gif"))
        }
    }
}

fun Context.imported(uri: Uri): Photo? {
    if (uri.scheme != "content" || uri.authority == "$packageName.share") return null
    fun shared():Photo {
        val b=bounds(uri)
        val size=runCatching {
            contentResolver.query(uri,arrayOf(Media.SIZE),null,null,null)?.use {if(it.moveToFirst())it.getLong(0) else null}
        }.getOrNull() ?: 0L
        return Photo(uri.toString(),System.currentTimeMillis(),b.outWidth,b.outHeight,bytes=size,gif=b.outMimeType=="image/gif")
    }
    try {
        val mediaUri = runCatching { MediaStore.getMediaUri(this,uri) }.getOrNull() ?: uri
        if (mediaUri.authority=="media" && mediaUri.pathSegments.contains("images")) {
            contentResolver.query(mediaUri,arrayOf(Media._ID,Media.DATE_ADDED,Media.WIDTH,Media.HEIGHT,
                Media.RELATIVE_PATH,Media.GENERATION_ADDED,Media.VOLUME_NAME,Media.SIZE,Media.MIME_TYPE),null,null,null)?.use {
                if(it.moveToFirst()){
                    val canonical=if(it.getString(6)==VOLUME)ContentUris.withAppendedId(collection,it.getLong(0)) else mediaUri
                    return Photo(canonical.toString(),it.getLong(1)*1000,it.getInt(2),it.getInt(3),it.getString(4).orEmpty(),it.getLong(5),
                        bytes=it.getLong(7),gif=it.getString(8)=="image/gif")
                }
            }
        }
    } catch(_:Exception){ /* Fall back to the shared content stream. */ }
    return runCatching {shared()}.getOrNull()
}

fun Context.bounds(uri: Uri): BitmapFactory.Options {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds=true }
    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it,null,opts) }
    if(opts.outWidth<=0 || opts.outHeight<=0) throw IOException("图片无法读取")
    return opts
}

fun decode(source: ImageDecoder.Source, limit: Int): Bitmap = ImageDecoder.decodeBitmap(source) { decoder,info,_ ->
    val size=info.size
    val scale = max(size.width,size.height).toDouble()/limit
    if(scale>1) decoder.setTargetSize((size.width/scale).toInt().coerceAtLeast(1),(size.height/scale).toInt().coerceAtLeast(1))
    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
}
fun Context.bitmap(uri: String, limit: Int) = decode(ImageDecoder.createSource(contentResolver,uri.toUri()),limit)
fun Bitmap.previewBytes() = ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.JPEG,90,it) }.toByteArray()
fun Bitmap.signature(side:Int=32): Signature {
    val small=scale(side,side,true)
    val pixels=IntArray(side*side)
    small.getPixels(pixels,0,side,0,0,side,side)
    return Signature(width.toDouble()/height, IntArray(pixels.size*3) { (pixels[it/3] shr (it%3*8)) and 255 })
}

fun Context.replacementProblem(s:Saved,reviewed:Boolean=false):String? {
    for((p,label) in listOf(s.old to "旧图",s.new to "新图")){
        val uri=p.uri.toUri()
        val fields=arrayOf(Media.GENERATION_ADDED,Media.IS_TRASHED,Media.IS_PENDING)
        val valid=contentResolver.query(uri,fields,null,null,null)?.use {
            it.moveToFirst() && it.getLong(0)==p.generation && it.getInt(1)==0 && it.getInt(2)==0
        }
        if(valid!=true)return "${label}不可用或媒体库记录已变动"
        val info=bounds(uri)
        if(minOf(info.outWidth,info.outHeight)!=minOf(p.width,p.height) ||
            maxOf(info.outWidth,info.outHeight)!=maxOf(p.width,p.height))return "${label}尺寸已变动"
    }
    return if(reviewed || bitmap(s.old.uri,384).signature(VERIFY_SIDE).sameArtwork(bitmap(s.new.uri,384).signature(VERIFY_SIDE)))null
        else "画面复核未通过"
}

fun Context.isTrashed(uri:String):Boolean? = runCatching {
    val args=android.os.Bundle().apply {putInt(MediaStore.QUERY_ARG_MATCH_TRASHED,MediaStore.MATCH_INCLUDE)}
    contentResolver.query(uri.toUri(),arrayOf(Media.IS_TRASHED),args,null)?.use {
        if(it.moveToFirst())it.getInt(0)==1 else null
    }
}.getOrNull()

fun Context.saveImage(old: Photo, v: Version, file: File, location: Int, naming: Int): Saved {
    val info = BitmapFactory.Options().apply { inJustDecodeBounds=true }
    BitmapFactory.decodeFile(file.absolutePath,info)
    if (info.outWidth<=0 || info.outHeight<=0 || info.outMimeType?.startsWith("image/")!=true) throw IOException("下载内容不是可用图片")
    val same = bitmap(old.uri,384).signature(VERIFY_SIDE).sameArtwork(decode(ImageDecoder.createSource(file),384).signature(VERIFY_SIDE))
    val dir = when(location) {
        1 -> "Pictures/寻绘/"+cleanName(v.artist).ifEmpty { "未知画师" }+"/"
        2 -> old.path.takeIf { it.startsWith("Pictures/") || it.startsWith("DCIM/") || it.startsWith("Download/") } ?: "Pictures/寻绘/"
        else -> "Pictures/寻绘/"
    }
    val name = targetName(v,naming,info.outMimeType.substringAfter('/').replace("jpeg","jpg"))
    val (photo,actual)=publish(file,name,dir,info)
    return Saved(old,photo,actual,same)
}

fun Context.publish(file:File,name:String,dir:String,info:BitmapFactory.Options):Pair<Photo,String>{
    val values = ContentValues().apply {
        put(Media.DISPLAY_NAME,name);put(Media.MIME_TYPE,info.outMimeType)
        put(Media.RELATIVE_PATH,dir);put(Media.IS_PENDING,1)
    }
    val destination=if(dir.startsWith("Download/"))MediaStore.Downloads.getContentUri(VOLUME) else collection
    val uri=contentResolver.insert(destination,values) ?: throw IOException("无法创建图片")
    try {
        val count = contentResolver.openOutputStream(uri)?.use { dest -> file.inputStream().use { it.copyTo(dest) } }
        if(count!=file.length()) throw IOException("写入不完整")
        val check=bounds(uri)
        if(check.outWidth!=info.outWidth || check.outHeight!=info.outHeight) throw IOException("保存校验失败")
        if(contentResolver.update(uri,ContentValues().apply { put(Media.IS_PENDING,0) },null,null)!=1)
            throw IOException("相册未能确认保存")
        val imageUri=ContentUris.withAppendedId(collection,ContentUris.parseId(uri))
        val fields=arrayOf(Media.DISPLAY_NAME,Media.RELATIVE_PATH,Media.GENERATION_ADDED,Media.DATE_ADDED,Media.ORIENTATION)
        repeat(4) {attempt->
            if(attempt>0)Thread.sleep(100L*attempt)
            val published=contentResolver.query(imageUri,fields,null,null,null)?.use {
                if(!it.moveToFirst() || it.getLong(2)<=0L)return@use null
                val rotate=it.getInt(4)%180!=0
                val path=it.getString(1) ?: dir
                Photo(imageUri.toString(),it.getLong(3)*1000,if(rotate)info.outHeight else info.outWidth,
                    if(rotate)info.outWidth else info.outHeight,path,it.getLong(2),true,file.length(),info.outMimeType=="image/gif") to (path+it.getString(0))
            }
            if(published!=null)return published
        }
        return Photo(imageUri.toString(),System.currentTimeMillis(),info.outWidth,info.outHeight,dir,owned=true,
            bytes=file.length(),gif=info.outMimeType=="image/gif") to (dir+name)
    } catch (e: Exception) {
        try { contentResolver.delete(uri,null,null) } catch (_:Exception) { /* Leave unpublished entry for system expiry. */ }
        throw e
    }
}
