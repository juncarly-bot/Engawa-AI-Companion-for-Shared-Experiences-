package dev.muse.plus;

import android.graphics.drawable.LayerDrawable;
import android.view.animation.*;
import android.widget.TextView;

/** View animation leaves the touch target and the property-based breathing track intact. */
final class GestureAnimation extends Animation {
    private final TextView view;
    private final BodyMotion.Cue cue;
    GestureAnimation(TextView view,BodyMotion.Cue cue){
        this.view=view;this.cue=cue;
        setDuration(cue.duration());
        setInterpolator(new LinearInterpolator());
    }
    @Override protected void applyTransformation(float t,Transformation transform){
        var p=cue.at(cue.start()+Math.round(cue.duration()*t));
        float density=view.getResources().getDisplayMetrics().density;
        float x=view.getWidth()/2f,y=view.getHeight()*.88f;
        var matrix=transform.getMatrix();
        matrix.setScale(1,1+p.stretch(),x,y);
        matrix.postRotate(p.tilt(),x,y);
        matrix.postTranslate(p.lean()*density,-p.rise()*density);
        if(view.getBackground() instanceof LayerDrawable parts)
            for(int i=0;i<parts.getNumberOfLayers();i++)
                if(parts.getDrawable(i) instanceof MovingLayer layer)layer.pose(p);
    }
}
