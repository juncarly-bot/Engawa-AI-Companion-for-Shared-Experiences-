package dev.muse.plus;

/** Delivery for already generated Japanese dialogue. Never inserts a reaction into the transcript. */
record Prosody(float pitch,float speed,float volume,int pauseMs) {
    static Prosody of(String text,String face){
        if(text.startsWith("ふふ"))return new Prosody(1.08f,.96f,.76f,180);
        if(text.startsWith("あは")||face.equals("laugh"))return new Prosody(1.13f,1.08f,.88f,130);
        if(text.startsWith("えっ")||face.equals("surprise"))return new Prosody(1.15f,1.05f,.83f,240);
        if(text.startsWith("ほっ"))return new Prosody(.95f,.89f,.74f,300);
        if(text.startsWith("まあ")||text.startsWith("へえ"))return new Prosody(1.08f,.98f,.84f,170);
        if(text.startsWith("ええ")||text.startsWith("うん"))return new Prosody(1.02f,1.04f,.70f,110);
        if(text.startsWith("はぁ"))return new Prosody(.91f,.83f,.65f,360);
        if(text.startsWith("うーん")||face.equals("think"))return new Prosody(.98f,.93f,.78f,320);
        if(face.equals("sad")||face.equals("worry"))return new Prosody(.94f,.92f,.72f,280);
        return new Prosody(1,1,.94f,160);
    }
}
