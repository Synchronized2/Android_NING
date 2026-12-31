package cloud.pcie.openaiq;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.io.File;
import java.util.*;
import org.json.*;

// Show files even if the chat was deleted. Never delete linked or external images.
final class ArtworkGallery {
    private final Activity screen;
    private final ConversationStore store;
    private final File root;

    ArtworkGallery(Activity screen, ConversationStore store) {
        this.screen = screen;
        this.store = store;
        root = new File(screen.getFilesDir(), "generated_images");
    }

    void show() {
        ConversationStore.IO.execute(() -> {
            try {
                File[] files = root.listFiles(f -> f.isFile() && f.getName().toLowerCase(Locale.ROOT)
                        .matches(".+\\.(png|jpe?g|webp)"));
                if (files == null || files.length == 0) { toast("暂无本地作品"); return; }
                Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
                Set<String> linked = store.linkedImages();
                List<File> unused = new ArrayList<>();
                long size = 0;
                for (File f : files) {
                    size += f.length();
                    if (!linked.contains(Uri.fromFile(f).toString())) unused.add(f);
                }
                String title = String.format(Locale.CHINA,"作品库 · %d 张 · %.1f MB",files.length,size/1048576.0);
                screen.runOnUiThread(() -> display(title, files, unused));
            } catch (RuntimeException e) { toast("读取作品失败"); }
        });
    }

    private void display(String title, File[] files, List<File> unused) {
        if (screen.isFinishing() || screen.isDestroyed()) return;
        GridView grid = new GridView(screen);
        grid.setNumColumns(3);
        int gap = Lake.dp(screen, 8);
        grid.setVerticalSpacing(gap);
        grid.setHorizontalSpacing(gap);
        grid.setPadding(2 * gap, gap, 2 * gap, gap);
        grid.setAdapter(new BaseAdapter() {
            public int getCount() { return files.length; }
            public File getItem(int i) { return files[i]; }
            public long getItemId(int i) { return i; }
            public View getView(int i, View reuse, ViewGroup parent) {
                FrameLayout cell;
                ImageView image;
                if (reuse == null) {
                    cell = new FrameLayout(screen);
                    cell.setBackground(Lake.shape(screen, Lake.SOFT, 14, 0));
                    cell.setClipToOutline(true);
                    image = new ImageView(screen);
                    image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    cell.addView(image, new FrameLayout.LayoutParams(-1, -1));
                } else {
                    cell = (FrameLayout) reuse;
                    image = (ImageView) cell.getChildAt(0);
                }
                int side = Math.max(1, grid.getColumnWidth());
                if (cell.getLayoutParams() == null || cell.getLayoutParams().height != side) {
                    cell.setLayoutParams(new AbsListView.LayoutParams(-1, side));
                }
                cell.setContentDescription(files[i].getName());
                image.setImageDrawable(null);
                ChatImages.load(image, Uri.fromFile(files[i]), 360, 360, image::setImageBitmap);
                return cell;
            }
        });
        grid.setOnItemClickListener((p,v,i,id) -> preview(files,i));
        AlertDialog.Builder dialog = new AlertDialog.Builder(screen).setTitle(title).setView(grid)
                .setNegativeButton("关闭",null);
        if (!unused.isEmpty()) dialog.setNeutralButton("清理未关联图片", (d,w) ->
            new AlertDialog.Builder(screen).setTitle("确认永久删除？")
                .setMessage("将清理 " + unused.size() + " 张已无聊天记录的本地原图。请先下载要保留的图片，已下载的副本不受影响。")
                .setNegativeButton("取消",null)
                .setPositiveButton("永久删除",(cd,cw) -> cleanup(unused)).show());
        dialog.show();
    }

    private void preview(File[] files,int index) {
        try {
            JSONArray items = new JSONArray();
            int first = Math.max(0,index-100);
            for (int i=first;i<Math.min(files.length,index+101);i++) {
                String name = files[i].getName();
                String type = java.net.URLConnection.guessContentTypeFromName(name);
                items.put(new JSONObject().put("uri",Uri.fromFile(files[i]).toString())
                        .put("name",name).put("mime",type == null ? "image/png" : type));
            }
            screen.startActivity(new Intent(screen,ImagePreviewActivity.class)
                    .putExtra(ImagePreviewActivity.EXTRA_GALLERY,items.toString())
                    .putExtra(ImagePreviewActivity.EXTRA_INDEX,index-first));
        } catch (JSONException e) { toast("图片信息无效"); }
    }

    private void cleanup(List<File> files) {
        ConversationStore.IO.execute(() -> {
            try {
                if (ImageGenerationService.snapshot(screen).running) { toast("请等待生图完成"); return; }
                Set<String> linked = store.linkedImages();
                int count = 0;
                for (File f : files) {
                    if (root.equals(f.getCanonicalFile().getParentFile())
                            && !linked.contains(Uri.fromFile(f).toString()) && f.delete()) count++;
                }
                ChatImages.trim();
                toast("已清理 " + count + " 张图片");
            } catch (Exception e) { toast("清理未完成"); }
        });
    }
    private void toast(String text) {
        screen.runOnUiThread(() -> {
            if (!screen.isDestroyed() && !screen.isFinishing()) Toast.makeText(screen,text,Toast.LENGTH_SHORT).show();
        });
    }
}
