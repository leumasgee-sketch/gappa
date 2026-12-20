package nie.translator.rtranslator.tools.gui.messages;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/**
 * mr113: lays buttons out left to right and moves one to the next line when it doesn't fit,
 * so a button is never squeezed (the owner's screenshot: "Slowly" lost its label in a narrow card).
 * Children keep their own size; margins come from {@link ViewGroup.MarginLayoutParams}.
 */
public class FlowRow extends ViewGroup {
    public FlowRow(Context c) {
        super(c);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int max = MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight();
        boolean bounded = MeasureSpec.getMode(widthSpec) != MeasureSpec.UNSPECIFIED;
        int x = 0, y = 0, lineH = 0, widest = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (v.getVisibility() == GONE) continue;
            MarginLayoutParams lp = (MarginLayoutParams) v.getLayoutParams();
            int room = bounded ? Math.max(0, max - lp.leftMargin - lp.rightMargin) : 0;
            v.measure(bounded ? MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST) : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int w = v.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
            int h = v.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
            if (bounded && x > 0 && x + w > max) {
                y += lineH;
                x = 0;
                lineH = 0;
            }
            x += w;
            lineH = Math.max(lineH, h);
            widest = Math.max(widest, x);
        }
        int width = bounded && MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY ? MeasureSpec.getSize(widthSpec) : widest + getPaddingLeft() + getPaddingRight();
        if (bounded) width = Math.min(width, MeasureSpec.getSize(widthSpec));
        setMeasuredDimension(width, resolveSize(y + lineH + getPaddingTop() + getPaddingBottom(), heightSpec));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int max = r - l - getPaddingLeft() - getPaddingRight();
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int x = 0, y = 0, lineH = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (v.getVisibility() == GONE) continue;
            MarginLayoutParams lp = (MarginLayoutParams) v.getLayoutParams();
            int w = v.getMeasuredWidth() + lp.leftMargin + lp.rightMargin;
            int h = v.getMeasuredHeight() + lp.topMargin + lp.bottomMargin;
            if (x > 0 && x + w > max) {
                y += lineH;
                x = 0;
                lineH = 0;
            }
            int left = getPaddingLeft() + (rtl ? max - x - w : x) + lp.leftMargin;
            int top = getPaddingTop() + y + lp.topMargin;
            v.layout(left, top, left + v.getMeasuredWidth(), top + v.getMeasuredHeight());
            x += w;
            lineH = Math.max(lineH, h);
        }
    }

    @Override
    protected LayoutParams generateDefaultLayoutParams() {
        return new MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }

    @Override
    public LayoutParams generateLayoutParams(android.util.AttributeSet attrs) {
        return new MarginLayoutParams(getContext(), attrs);
    }

    @Override
    protected LayoutParams generateLayoutParams(LayoutParams p) {
        return p instanceof MarginLayoutParams ? new MarginLayoutParams((MarginLayoutParams) p) : new MarginLayoutParams(p);
    }

    @Override
    protected boolean checkLayoutParams(LayoutParams p) {
        return p instanceof MarginLayoutParams;
    }
}
