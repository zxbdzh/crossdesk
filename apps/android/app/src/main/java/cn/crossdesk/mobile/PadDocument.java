package cn.crossdesk.mobile;

import android.content.ContentResolver;
import android.net.Uri;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** 文件选择器给出的内容和长度均不可信，读取中就限制大小。 */
final class PadDocument {
    static PadLayout read(InputStream input,Map<Integer,String> keys)throws IOException{
        if(input==null)throw new IOException("No input");
        ByteArrayOutputStream result=new ByteArrayOutputStream();
        byte[] chunk=new byte[4096];
        for(int n;(n=input.read(chunk))!=-1;){
            if(n==0||result.size()+n>PadLayout.MAX_BYTES)throw new IOException("Invalid size");
            result.write(chunk,0,n);
        }
        String json=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(result.toByteArray())).toString();
        return PadLayout.decode(json,keys);
    }
    static PadLayout transfer(ContentResolver resolver,Uri uri,String export,Map<Integer,String> keys)throws IOException{
        if(export==null){
            try(InputStream stream=resolver.openInputStream(uri)){return read(stream,keys);}
        }
        try(OutputStream out=resolver.openOutputStream(uri,"wt")){
            if(out==null)throw new IOException("No output");
            out.write(export.getBytes(StandardCharsets.UTF_8));
        }
        return null;
    }
}
