package app.waevue.demo.account;

import android.graphics.*;
import android.media.ExifInterface;
import java.io.*;

public final class Avatar {
    public static byte[] read(InputStream input,int limit) throws IOException {
        if (input==null) throw new IOException();
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        byte[] buffer=new byte[8192];
        int n;
        while ((n=input.read(buffer))!=-1) {
            if (data.size()+n>limit) throw new IOException();
            data.write(buffer,0,n);
        }
        return data.toByteArray();
    }

    public static Bitmap crop(byte[] data) throws IOException {
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,opts);
        if (opts.outWidth<=0 || opts.outHeight<=0) throw new IOException();
        opts.inSampleSize=1;
        while (Math.max(opts.outWidth,opts.outHeight)/opts.inSampleSize>1600) opts.inSampleSize*=2;
        opts.inJustDecodeBounds=false;
        Bitmap source=BitmapFactory.decodeByteArray(data,0,data.length,opts);
        if (source==null) throw new IOException();
        int orientation=1;
        try {
            orientation=new ExifInterface(new ByteArrayInputStream(data))
                    .getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
        } catch (IOException ignored) {}
        int size=Math.min(source.getWidth(),source.getHeight());
        int side=Math.min(512,size);
        Bitmap dest=Bitmap.createBitmap(side,side,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(dest);
        canvas.drawColor(Color.WHITE);
        canvas.translate(side/2f,side/2f);
        switch (orientation) {
            case 2: canvas.scale(-1,1); break;
            case 3: canvas.rotate(180); break;
            case 4: canvas.scale(1,-1); break;
            case 5: canvas.rotate(90); canvas.scale(1,-1); break;
            case 6: canvas.rotate(90); break;
            case 7: canvas.rotate(90); canvas.scale(-1,1); break;
            case 8: canvas.rotate(-90); break;
        }
        canvas.scale((float)side/size,(float)side/size);
        canvas.drawBitmap(source,-source.getWidth()/2f,-source.getHeight()/2f,new Paint(Paint.FILTER_BITMAP_FLAG));
        source.recycle();
        return dest;
    }

    public static byte[] jpeg(Bitmap bitmap) throws IOException {
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        for (int quality=92;quality>=32;quality-=10) {
            data.reset();
            if (bitmap.compress(Bitmap.CompressFormat.JPEG,quality,data) && data.size()<=256*1024)
                return data.toByteArray();
        }
        throw new IOException();
    }
}
